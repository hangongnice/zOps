import { expect, it } from 'vitest'
import workletSource from '../audio/voiceCapture.worklet.js?raw'
import { runInNewContext } from 'node:vm'

interface Worklet {
  port: { onmessage: (event: { data: { type: string } }) => void }
  process: (inputs: Float32Array[][], outputs: Float32Array[][]) => boolean
}
function worklet() {
  const messages: Array<{ type: string; samples?: Float32Array }> = []
  let registered: unknown
  class Processor {
    port = { onmessage: undefined, postMessage: (value: { type: string; samples?: Float32Array }) => messages.push(value) }
  }
  runInNewContext(workletSource, {
    AudioWorkletProcessor: Processor, Float32Array,
    registerProcessor: (name: string, ctor: unknown) => { expect(name).toBe('opsmind-voice-capture'); registered = ctor },
  })
  return { processor: new (registered as new () => Worklet)(), messages }
}
it('多声道平均为单声道，输出静音避免麦克风回放', () => {
  const { processor, messages } = worklet()
  const output = new Float32Array(2048).fill(1)
  processor.process([[new Float32Array(2048).fill(.2), new Float32Array(2048).fill(.6)]], [[output]])
  expect(messages).toHaveLength(1)
  expect(messages[0]!.samples).toHaveLength(2048)
  expect(messages[0]!.samples![0]).toBeCloseTo(.4)
  expect(output.every(x => x === 0)).toBe(true)
})
it('不足2048采样的尾部按真实长度发出，不丢失或填零成整块', () => {
  const { processor, messages } = worklet()
  processor.process([[new Float32Array([.1, .2, .3])]], [[new Float32Array(3)]])
  expect(messages).toHaveLength(0)
  processor.port.onmessage({ data: { type: 'flush' } })
  expect(messages.map(x => x.type)).toEqual(['samples', 'flushed'])
  expect(messages[0]!.samples).toHaveLength(3)
  expect(messages[0]!.samples![2]).toBeCloseTo(.3)
  processor.port.onmessage({ data: { type: 'flush' } })
  expect(messages.map(x => x.type)).toEqual(['samples', 'flushed', 'flushed'])
})
it('跨音频帧拼接仍保持样本顺序', () => {
  const { processor, messages } = worklet()
  processor.process([[new Float32Array(1024).fill(.1)]], [])
  processor.process([[new Float32Array(1536).fill(.2)]], [])
  processor.port.onmessage({ data: { type: 'flush' } })
  expect(messages.filter(x => x.type === 'samples').map(x => x.samples!.length)).toEqual([2048, 512])
  expect(messages[0]!.samples![1023]).toBeCloseTo(.1)
  expect(messages[0]!.samples![1024]).toBeCloseTo(.2)
  expect(messages[1]!.samples![511]).toBeCloseTo(.2)
})
