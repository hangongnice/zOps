import { workspacePath } from '@/utils/workspace'
import type { App } from 'vue'
import { version } from '../../package.json'

// 只上报事件类型、静态路由和构建版本，不发送堆栈、正文、URL 查询或用户凭据。
export function installErrorTelemetry(app: App) {
  let last = 0
  const send = (kind: 'vue' | 'window' | 'promise' | 'resource') => {
    if (Date.now()-last < 5000) return
    last = Date.now()
    const route = /^\/[a-z-]{0,40}$/.test(location.pathname) ? location.pathname : '/'
    void fetch(workspacePath('/api/client-errors'), {
      method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ kind, route, release: import.meta.env.VITE_RELEASE || version }), keepalive: true,
    }).catch(() => { /* 观测依赖异常不影响业务，也不能递归上报 */ })
  }
  app.config.errorHandler = () => { send('vue'); window.dispatchEvent(new CustomEvent('opsmind:ui-error')) }
  const onError = (event: ErrorEvent | Event) => send(event.target && event.target !== window ? 'resource' : 'window')
  const onRejection = () => send('promise')
  window.addEventListener('error', onError, true)
  window.addEventListener('unhandledrejection', onRejection)
  const unmount = app.unmount.bind(app)
  app.unmount = () => {
    window.removeEventListener('error', onError, true)
    window.removeEventListener('unhandledrejection', onRejection)
    unmount()
  }
}
