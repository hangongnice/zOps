/** 浏览器多线程下载：支持 File System Access API 时分片写盘，否则回退普通下载。 */

const CHUNK = 8 * 1024 * 1024
const CONCURRENCY = 4

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  signal?.throwIfAborted()
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort)
      resolve()
    }, ms)
    function onAbort() {
      clearTimeout(timer)
      reject(signal?.reason)
    }
    signal?.addEventListener('abort', onAbort, { once: true })
  })
}

async function pool<T>(items: T[], size: number, worker: (item: T) => Promise<void>) {
  let cursor = 0
  const runners = Array.from({ length: Math.min(size, items.length) }, async () => {
    while (cursor < items.length) {
      const item = items[cursor]
      cursor += 1
      await worker(item)
    }
  })
  await Promise.all(runners)
}

/**
 * 取一个分片，必须严格落在请求的 [start, end] 上。
 *
 * <p>只重试网络层失败；200 整文件、Range 对不上、长度不符都属于服务端行为，
 * 重试不会变好，直接拒绝——否则会把整文件或错位数据写到别的偏移上。
 */
async function fetchRange(url: string, start: number, end: number, total: number, signal?: AbortSignal): Promise<ArrayBuffer> {
  const expected = end - start + 1
  let last: unknown
  for (let i = 0; i < 3; i++) {
    signal?.throwIfAborted()
    let r: Response
    try {
      r = await fetch(url, {
        credentials: 'include',
        headers: { Range: `bytes=${start}-${end}` },
        signal,
      })
    } catch (e) {
      signal?.throwIfAborted()
      last = e
      if (i < 2) await sleep(500 * 2 ** i, signal)
      continue
    }
    if (signal?.aborted) {
      void cancelBody(r)
      signal.throwIfAborted()
    }
    if (r.status !== 206) {
      void cancelBody(r)
      throw new Error(`下载失败（分片响应 ${r.status}）`)
    }
    const cr = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(r.headers.get('Content-Range') ?? '')
    if (!cr || Number(cr[1]) !== start || Number(cr[2]) !== end || Number(cr[3]) !== total) {
      void cancelBody(r)
      throw new Error('下载失败（分片范围与预期不符）')
    }
    let buf: ArrayBuffer
    try {
      buf = await r.arrayBuffer()
    } catch (e) {
      signal?.throwIfAborted()
      last = e
      if (i < 2) await sleep(500 * 2 ** i, signal)
      continue
    }
    if (buf.byteLength !== expected) throw new Error('下载失败（分片长度不符）')
    return buf
  }
  throw last
}

/** 协议错误时立刻掐断响应体，别让 200 整文件继续传完；取消失败不能盖掉原错误。 */
async function cancelBody(r: Response): Promise<void> {
  try {
    await r.body?.cancel()
  } catch {
    // 忽略：这里只是尽力止损
  }
}

function anchorDownload(url: string, fileName: string) {
  const a = document.createElement('a')
  a.href = url
  a.download = fileName
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
}

export interface SaveFileTarget {
  createWritable: () => Promise<{
    write: (d: { type: 'write'; position: number; data: ArrayBuffer }) => Promise<void>
    close: () => Promise<void>
    abort: () => Promise<void>
  }>
}

/**
 * 在点击事件的用户激活期内取保存句柄。
 *
 * <p>必须在任何 await 远端接口之前调用：轮询等异步之后浏览器已判定失去激活，
 * showSaveFilePicker 会直接拒绝。不支持 FSA 返回 null，用户取消则抛 AbortError。
 */
export async function pickSaveFile(fileName: string): Promise<SaveFileTarget | null> {
  const picker = (window as unknown as {
    showSaveFilePicker?: (o: { suggestedName: string }) => Promise<SaveFileTarget>
  }).showSaveFilePicker
  if (!picker) return null
  // WebIDL 要求原生方法在 window 上调用，解构出来直接调会丢接收者
  return picker.call(window, { suggestedName: fileName })
}

export interface MultiDownloadOptions {
  url: string
  fileName: string
  size: number
  /** 点击时已取到的句柄；null 表示浏览器不支持，走普通下载。 */
  handle: SaveFileTarget | null
  signal?: AbortSignal
  onProgress?: (doneBytes: number) => void
}

/**
 * 下载入口。
 *
 * <p>句柄由调用方在用户激活期内取好，这里 4 路 Range 并发拉取并写在各自偏移；
 * 无句柄（不支持 FSA）退化为普通 <a> 下载。
 */
export async function multiDownload(opts: MultiDownloadOptions): Promise<'multi' | 'plain'> {
  const { signal } = opts
  signal?.throwIfAborted()
  if (!opts.handle) {
    anchorDownload(opts.url, opts.fileName)
    return 'plain'
  }

  const writable = await opts.handle.createWritable()
  let done = 0
  let failure: unknown = null
  try {
    const ranges: Array<[number, number]> = []
    for (let start = 0; start < opts.size; start += CHUNK) {
      ranges.push([start, Math.min(opts.size, start + CHUNK) - 1])
    }
    // 失败只记录不抛出，等所有 worker 退出后再 abort，避免 abort 之后还有分片写盘
    await pool(ranges, CONCURRENCY, async ([start, end]) => {
      if (failure || signal?.aborted) return
      try {
        const buf = await fetchRange(opts.url, start, end, opts.size, signal)
        if (failure) return
        signal?.throwIfAborted()
        await writable.write({ type: 'write', position: start, data: buf })
        signal?.throwIfAborted()
        done += buf.byteLength
        opts.onProgress?.(done)
      } catch (e) {
        failure ??= e
      }
    })
    signal?.throwIfAborted()
    if (failure) throw failure
    await writable.close()
    return 'multi'
  } catch (e) {
    await writable.abort().catch(() => { /* 保留原始下载错误 */ })
    throw e
  }
}
