// 语音采集 AudioWorklet：把麦克风的多声道输入平均成单声道，
// 每攒满 2048 个采样就转交主线程（连缓冲一起转移，不做额外复制）。
// 输出始终写 0：采集不需要回放，避免把麦克风里的声音再放出来。
// 不访问网络，不依赖任何外部库。

const BLOCK_SAMPLES = 2048

class VoiceCaptureProcessor extends AudioWorkletProcessor {
  constructor() {
    super()
    this.buffer = new Float32Array(BLOCK_SAMPLES)
    this.filled = 0
    // 主线程喊 flush 时，把不足一块的尾巴也发出去，再回执 flushed。
    this.port.onmessage = event => {
      if (event.data && event.data.type === 'flush') {
        if (this.filled > 0) this.send()
        this.port.postMessage({ type: 'flushed' })
      }
    }
  }

  send() {
    const samples = this.filled === BLOCK_SAMPLES ? this.buffer : this.buffer.slice(0, this.filled)
    this.port.postMessage({ type: 'samples', samples }, [samples.buffer])
    this.buffer = new Float32Array(BLOCK_SAMPLES)
    this.filled = 0
  }

  process(inputs, outputs) {
    // 输出保持静音（有的浏览器输出缓冲不保证是 0，这里显式清一遍）。
    const output = outputs[0]
    if (output) for (const channel of output) channel.fill(0)

    const input = inputs[0]
    // 没有输入源时（比如麦克风刚断开）什么都不用送，等下一帧。
    if (!input || input.length === 0) return true

    const channels = input.length
    const frames = input[0].length
    for (let i = 0; i < frames; i++) {
      let sum = 0
      for (let c = 0; c < channels; c++) sum += input[c][i] || 0
      this.buffer[this.filled++] = sum / channels
      if (this.filled === BLOCK_SAMPLES) this.send()
    }
    return true
  }
}

registerProcessor('opsmind-voice-capture', VoiceCaptureProcessor)
