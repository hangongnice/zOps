import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { afterEach, expect, it, vi } from 'vitest'

const source = readFileSync('public/startup.js', 'utf8')
const html = readFileSync('index.html', 'utf8')

function boot(storage: Pick<Storage, 'getItem' | 'setItem'> = sessionStorage) {
  document.body.innerHTML = html.slice(html.indexOf('<div id="app">'), html.indexOf('<script src="/startup.js"'))
  const events = new EventTarget()
  const reload = vi.fn()
  runInNewContext(source, { document, window: events, sessionStorage: storage, location: { reload }, setTimeout, clearTimeout })
  return { events, reload, retry: document.querySelector<HTMLButtonElement>('#startup-retry')! }
}

afterEach(() => {
  vi.useRealTimers()
  document.body.innerHTML = ''
  sessionStorage.clear()
})

it('入口模块与分包失败共用一次重试，持续失败时允许手动重新加载', () => {
  vi.useFakeTimers()
  const first = boot()
  const error = new Event('error')
  Object.defineProperty(error, 'target', { value: { tagName: 'SCRIPT', type: 'module' } })
  first.events.dispatchEvent(error)
  expect(first.reload).toHaveBeenCalledOnce()
  first.events.dispatchEvent(new Event('vite:preloadError'))
  expect(first.reload).toHaveBeenCalledOnce()
  const second = boot()
  second.events.dispatchEvent(new Event('zops:startup-failed'))
  expect(second.reload).not.toHaveBeenCalled()
  expect(second.retry.hidden).toBe(false)
  second.retry.click()
  expect(second.reload).toHaveBeenCalledOnce()
})

it('存储不可用时不自动刷新，启动完成后不打断当前页面', () => {
  vi.useFakeTimers()
  const { events, retry, reload } = boot({ getItem: () => { throw new Error('blocked') }, setItem: vi.fn() })
  events.dispatchEvent(new Event('vite:preloadError'))
  expect(retry.hidden).toBe(false)
  expect(reload).not.toHaveBeenCalled()
  const ready = boot()
  ready.events.dispatchEvent(new Event('zops:started'))
  ready.events.dispatchEvent(new Event('vite:preloadError'))
  vi.advanceTimersByTime(15000)
  expect(ready.reload).not.toHaveBeenCalled()
  expect(ready.retry.hidden).toBe(true)
})
