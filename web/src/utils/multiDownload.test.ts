import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { multiDownload, pickSaveFile } from './multiDownload'

const MiB = 1024 * 1024
const CHUNK = 8 * MiB

function deferred<T = void>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}

function rangeResponse(body: Uint8Array, start: number, end: number, total: number): Response {
  const headers = new Map<string, string>([
    ['Content-Range', `bytes ${start}-${end}/${total}`],
    ['Content-Type', 'application/octet-stream'],
  ])
  return {
    status: 206,
    headers: { get: (name: string) => headers.get(name) ?? null },
    arrayBuffer: async () => body.buffer.slice(body.byteOffset, body.byteOffset + body.byteLength),
  } as unknown as Response
}

function fullResponse(body: Uint8Array, cancelled: number[] = []): Response {
  return {
    status: 200,
    headers: { get: () => null },
    arrayBuffer: async () => body.buffer.slice(0),
    body: { cancel: async () => { cancelled.push(1) } },
  } as unknown as Response
}

function memHandle() {
  const writes: { position: number; data: ArrayBuffer }[] = []
  const aborts: number[] = []
  const handle = {
    createWritable: async () => ({
      write: async (d: { type: 'write'; position: number; data: ArrayBuffer }) => {
        writes.push({ position: d.position, data: d.data })
      },
      close: async () => {},
      abort: async () => { aborts.push(1) },
    }),
  }
  return { handle, writes, aborts }
}

function bodyOf(start: number, end: number) {
  const buf = new Uint8Array(end - start + 1)
  for (let i = 0; i < buf.length; i++) buf[i] = (start + i) % 251
  return buf
}

function rangeOf(init: RequestInit): [number, number] {
  const m = /bytes=(\d+)-(\d+)/.exec(String((init.headers as Record<string, string>).Range))!
  return [Number(m[1]), Number(m[2])]
}

const originalFetch = globalThis.fetch
const win = window as unknown as Record<string, unknown>
let savedPicker: unknown

beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn())
  savedPicker = win.showSaveFilePicker
})
afterEach(() => {
  globalThis.fetch = originalFetch
  if (savedPicker === undefined) delete win.showSaveFilePicker
  else win.showSaveFilePicker = savedPicker
})

describe('pickSaveFile', () => {
  it('returns null when the browser has no File System Access API', async () => {
    delete win.showSaveFilePicker
    expect(await pickSaveFile('a.bin')).toBeNull()
  })

  it('calls the native picker with window as receiver', async () => {
    const seen: unknown[] = []
    let picked = ''
    win.showSaveFilePicker = function (this: unknown, opts: { suggestedName: string }) {
      seen.push(this)
      picked = opts.suggestedName
      return Promise.resolve({ createWritable: async () => ({}) })
    }
    await pickSaveFile('a.bin')
    expect(seen).toEqual([window])
    expect(picked).toBe('a.bin')
  })
})

describe('multiDownload chunked writes', () => {
  it('writes each Range at its own offset and reports progress', async () => {
    // 20MiB = 8 + 8 + 4，三个分片各自落在 0 / 8MiB / 16MiB
    const size = 20 * MiB
    const { handle, writes } = memHandle()
    const progress: number[] = []
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init: RequestInit) => {
      const [start, end] = rangeOf(init)
      return rangeResponse(bodyOf(start, end), start, end, size)
    }))

    await multiDownload({ url: '/dl', fileName: 'a.bin', size, handle,
      onProgress: d => progress.push(d) })

    expect(writes.map(w => w.position).sort((a, b) => a - b)).toEqual([0, CHUNK, 2 * CHUNK])
    for (const w of writes) {
      const got = new Uint8Array(w.data)
      expect(got.byteLength).toBe(Math.min(CHUNK, size - w.position))
      // 逐字节比较大数组太慢，抽样首尾与中段确认落在对的偏移
      for (const i of [0, Math.floor(got.length / 2), got.length - 1]) {
        expect(got[i]).toBe((w.position + i) % 251)
      }
    }
    expect(progress.at(-1)).toBe(size)
  })

  it('rejects a 200 whole-file response, cancels its body and writes nothing', async () => {
    const { handle, writes, aborts } = memHandle()
    const cancelled: number[] = []
    vi.stubGlobal('fetch', vi.fn(async () => fullResponse(bodyOf(0, MiB - 1), cancelled)))

    await expect(multiDownload({ url: '/dl', fileName: 'a.bin', size: MiB, handle }))
      .rejects.toThrow(/分片响应 200/)
    expect(cancelled).toHaveLength(1)
    expect(writes).toHaveLength(0)
    expect(aborts).toHaveLength(1)
  })

  it('rejects a mismatched Content-Range', async () => {
    const { handle, writes } = memHandle()
    vi.stubGlobal('fetch', vi.fn(async () => rangeResponse(bodyOf(0, MiB - 1), 0, MiB - 1, 9 * MiB)))

    await expect(multiDownload({ url: '/dl', fileName: 'a.bin', size: MiB, handle }))
      .rejects.toThrow(/范围/)
    expect(writes).toHaveLength(0)
  })

  it('rejects a truncated body even when the headers look right', async () => {
    const { handle, writes } = memHandle()
    vi.stubGlobal('fetch', vi.fn(async () => rangeResponse(bodyOf(0, 1023), 0, MiB - 1, MiB)))

    await expect(multiDownload({ url: '/dl', fileName: 'a.bin', size: MiB, handle }))
      .rejects.toThrow(/长度/)
    expect(writes).toHaveLength(0)
  })

  it('waits for in-flight workers before aborting so nothing is written after abort', async () => {
    // 20MiB 正好三个分片：0 号立刻 200 失败，1、2 号卡住，验证排空后才 abort
    const size = 20 * MiB
    const { handle, writes, aborts } = memHandle()
    const slow = deferred()
    const failed = deferred()
    const started: number[] = []
    let wroteAfterAbort = false
    const guarded = {
      createWritable: async () => {
        const inner = await handle.createWritable()
        return {
          ...inner,
          write: async (d: { type: 'write'; position: number; data: ArrayBuffer }) => {
            if (aborts.length) wroteAfterAbort = true
            await inner.write(d)
          },
        }
      },
    }
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init: RequestInit) => {
      const [start, end] = rangeOf(init)
      started.push(start)
      if (start === 0) {
        failed.resolve()
        return fullResponse(bodyOf(0, end))
      }
      await slow.promise
      return rangeResponse(bodyOf(start, end), start, end, size)
    }))

    const run = multiDownload({ url: '/dl', fileName: 'a.bin', size, handle: guarded })
    run.catch(() => {})

    // 有界等待：三个分片都在飞、0 号已读到 200
    await vi.waitFor(() => expect(started).toHaveLength(3), { timeout: 1000 })
    await failed.promise
    await new Promise(r => setTimeout(r, 0)) // 让 0 号把失败记下来

    // 慢分片还没返回，此时不能 abort
    expect(aborts).toHaveLength(0)
    slow.resolve()

    await expect(run).rejects.toThrow(/分片响应 200/)
    expect(aborts).toHaveLength(1)
    expect(wroteAfterAbort).toBe(false)
    expect(writes).toHaveLength(0)
  })

  it('aborts active fetches and retry waits, drains workers, and never commits a partial file', async () => {
    const signal = new AbortController()
    const writer = { write: vi.fn(), close: vi.fn(), abort: vi.fn().mockResolvedValue(undefined) }
    const stalledResponse = deferred<Response>()
    const endedFetches = vi.fn()
    const size = 5 * CHUNK
    const network = vi.fn((_url: string, init: RequestInit) => {
      const [start] = rangeOf(init)
      expect(init.signal).toBe(signal.signal)
      if (start === 0) return stalledResponse.promise
      if (start === CHUNK) return Promise.reject(new TypeError('network error'))
      return new Promise<Response>((_resolve, reject) => {
        init.signal!.addEventListener('abort', () => {
          endedFetches()
          reject(init.signal!.reason)
        }, { once: true })
      })
    })
    vi.stubGlobal('fetch', network)
    const run = multiDownload({
      url: '/dl', fileName: 'a.bin', size, signal: signal.signal,
      handle: { createWritable: async () => writer },
    })
    const rejected = expect(run).rejects.toHaveProperty('name', 'AbortError')
    await vi.waitFor(() => expect(network).toHaveBeenCalledTimes(4))
    signal.abort()
    expect(endedFetches).toHaveBeenCalledTimes(2)
    expect(writer.abort).not.toHaveBeenCalled()
    stalledResponse.resolve(rangeResponse(new Uint8Array(CHUNK), 0, CHUNK - 1, size))
    await rejected
    expect(network).toHaveBeenCalledTimes(4)
    expect(writer.write).not.toHaveBeenCalled()
    expect(writer.close).not.toHaveBeenCalled()
    expect(writer.abort).toHaveBeenCalledTimes(1)
  })
})

describe('multiDownload fallback', () => {
  it('uses a plain anchor download when no handle is available', async () => {
    const clicked: string[] = []
    const original = document.createElement.bind(document)
    vi.spyOn(document, 'createElement').mockImplementation((tag: string) => {
      const el = original(tag)
      if (tag === 'a') {
        ;(el as HTMLAnchorElement).click = () => clicked.push((el as HTMLAnchorElement).download)
      }
      return el
    })

    const mode = await multiDownload({ url: '/dl', fileName: 'a.bin', size: 10, handle: null })
    expect(mode).toBe('plain')
    expect(clicked).toEqual(['a.bin'])
    vi.restoreAllMocks()
  })
})
