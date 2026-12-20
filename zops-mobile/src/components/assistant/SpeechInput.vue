<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../../lib/state'
import { message } from '../../lib/api'
import { ask } from '../../lib/ui'
import { bridge } from '../../lib/assistant/live'
import { encodeVoiceWav } from '../../lib/assistant/voicePcm'
import worklet from '../../lib/assistant/voiceCapture.worklet.js?url&no-inline'
import AiSheet from './AiSheet.vue'

const props = defineProps<{ speech: boolean; disabled: boolean }>()
const emit = defineEmits<{
  transcript: [text: string]
  keyboard: [reason: string]
  active: [value: boolean]
}>()
const client = api()
const state = ref<'idle' | 'system' | 'ready' | 'asking' | 'recording' | 'transcribing'>('idle')
const problem = ref('')
const seconds = ref(0)
const level = ref(0)
let stream: MediaStream | undefined
let audio: AudioContext | undefined
let node: AudioWorkletNode | undefined
let source: MediaStreamAudioSourceNode | undefined
let timer = 0
let deadline = 0
let job: AbortController | undefined
watch(state, (s) => emit('active', s !== 'idle'), { flush: 'sync' })

function release() {
  clearInterval(timer)
  clearTimeout(deadline)
  document.removeEventListener('visibilitychange', hide)
  if (node) node.port.onmessage = null
  node?.port.close()
  node?.disconnect()
  source?.disconnect()
  stream?.getTracks().forEach((track) => track.stop())
  void audio?.close().catch(() => {})
  node = source = audio = stream = undefined
}
function close() {
  job?.abort()
  job = undefined
  release()
  state.value = 'idle'
}
function hide() {
  if (document.hidden && state.value === 'recording') close()
}
onBeforeUnmount(close)

function keyboard(reason = '可点输入法上的麦克风进行听写') {
  close()
  emit('keyboard', reason)
}
async function open() {
  if (props.disabled || state.value !== 'idle') return
  problem.value = ''
  if (
    props.speech &&
    client.base.startsWith('https:') &&
    typeof navigator.mediaDevices?.getUserMedia === 'function' &&
    typeof AudioContext !== 'undefined' &&
    typeof AudioWorkletNode !== 'undefined'
  ) {
    state.value = 'ready'
    return
  }
  state.value = 'system'
  const task = (job = new AbortController())
  try {
    const available = await bridge.hasDictation()
    if (task.signal.aborted) return
    if (!available.available) return keyboard()
    if (
      !(await ask(
        '使用系统语音输入？',
        '由手机系统识别，文字只填入草稿。请勿口述密码或密钥。',
        '开始输入'
      )) ||
      task.signal.aborted
    )
      return
    const result = await bridge.dictate()
    if (!task.signal.aborted && result.text?.trim()) emit('transcript', result.text.trim())
  } catch {
    if (!task.signal.aborted) keyboard()
  } finally {
    if (job === task) close()
  }
}

function fail(reason: string) {
  job?.abort()
  job = undefined
  release()
  problem.value = reason
  state.value = 'ready'
}

async function start() {
  if (state.value !== 'ready') return
  problem.value = ''
  state.value = 'asking'
  const task = (job = new AbortController())
  const chunks: Float32Array[] = []
  let count = 0
  try {
    const ctx = (audio = new AudioContext({ sampleRate: 16000 }))
    // Prepare the encoder before opening the microphone.
    deadline = window.setTimeout(() => fail('录音初始化超时，请重试或使用输入法。'), 8000)
    await Promise.all([ctx.resume(), ctx.audioWorklet.addModule(worklet)])
    if (task.signal.aborted) return
    clearTimeout(deadline)
    const media = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1 } })
    if (task.signal.aborted) {
      media.getTracks().forEach((t) => t.stop())
      return
    }
    stream = media
    if (document.hidden) return close()
    const capture = (node = new AudioWorkletNode(ctx, 'opsmind-voice-capture'))
    const interrupted = () => {
      if (!task.signal.aborted && state.value === 'recording') fail('录音已中断，请重试')
    }
    capture.onprocessorerror = interrupted
    media.getAudioTracks()[0].onended = interrupted
    const max = Math.min(ctx.sampleRate * 120, Math.floor((8 * 1024 * 1024 - 44) / 2))
    capture.port.onmessage = (e: MessageEvent<{ type: string; samples?: Float32Array }>) => {
      if (task.signal.aborted) return
      if (e.data.type === 'flushed') {
        release()
        void upload(chunks, ctx.sampleRate, task)
      } else if (e.data.samples && count < max) {
        const block = e.data.samples.subarray(0, max - count)
        chunks.push(block)
        count += block.length
        level.value = Math.min(1, Math.sqrt(block.reduce((s, v) => s + v * v, 0) / block.length) * 9)
        if (count === max) finish()
      }
    }
    source = ctx.createMediaStreamSource(media)
    source.connect(capture)
    capture.connect(ctx.destination)
    seconds.value = level.value = 0
    state.value = 'recording'
    document.addEventListener('visibilitychange', hide)
    timer = window.setInterval(() => seconds.value++, 1000)
    deadline = window.setTimeout(finish, 120000)
  } catch (e) {
    if (!task.signal.aborted)
      fail(
        e instanceof DOMException && e.name === 'NotAllowedError'
          ? '麦克风权限未开启，可在系统设置中允许录音。'
          : '无法使用麦克风，请检查录音设备。'
      )
  }
}

function finish() {
  if (state.value !== 'recording' || !node) return
  state.value = 'transcribing'
  clearInterval(timer)
  clearTimeout(deadline)
  source?.disconnect()
  node.port.postMessage({ type: 'flush' })
  deadline = window.setTimeout(() => fail('录音中断，请重试'), 2000)
}
async function upload(chunks: Float32Array[], rate: number, task: AbortController) {
  try {
    if (!chunks.some((part) => part.some((v) => Math.abs(v) > 0.003)))
      return fail('没有检测到声音，请靠近麦克风重试。')
    const r = await client.transcribe(encodeVoiceWav(chunks, rate), task.signal)
    if (task.signal.aborted) return
    if (!r?.text?.trim()) return fail('没有识别到语音，请重试。')
    emit('transcript', r.text.trim())
    close()
  } catch (e) {
    if (!task.signal.aborted && client.active) fail(message(e))
  }
}
</script>

<template>
  <button class="icon-tool" :disabled="disabled || state !== 'idle'" aria-label="语音输入" @click="open">
    <svg
      width="17"
      height="17"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="1.7"
      stroke-linecap="round"
      aria-hidden="true"
    >
      <rect x="9" y="2" width="6" height="13" rx="3" />
      <path d="M5 11a7 7 0 0 0 14 0M12 18v4m-3 0h6" />
    </svg>
  </button>
  <Teleport defer to=".ai-page">
    <AiSheet v-if="state !== 'idle' && state !== 'system'" title="语音输入" @close="close">
      <div class="stack">
        <template v-if="state === 'ready'">
          <div v-if="problem" role="alert" class="chip bad">{{ problem }}</div>
          <div>
            结束录音或满 120 秒后，音频将经当前服务提交给 DeepSeek 转写。文字只填入草稿，请勿口述密码或密钥。
          </div>
        </template>
        <div v-else-if="state === 'recording'" class="flex">
          <span class="red">录音中 · {{ seconds }} 秒</span>
          <span class="bars grow"
            ><i :style="{ width: Math.round(level * 100) + '%', background: 'var(--rz-teal)' }"
          /></span>
        </div>
        <div v-else role="status">{{ state === 'asking' ? '正在请求麦克风权限…' : '正在转写…' }}</div>
        <div class="actions">
          <button v-if="state === 'ready'" class="btn" @click="keyboard()">使用输入法</button>
          <button v-else class="btn" @click="close">
            {{ state === 'transcribing' ? '放弃结果' : '取消' }}
          </button>
          <button v-if="state === 'ready'" class="btn primary wide" @click="start">开始录音</button>
          <button v-if="state === 'recording'" class="btn primary wide" @click="finish">结束并转写</button>
        </div>
      </div>
    </AiSheet>
  </Teleport>
</template>
