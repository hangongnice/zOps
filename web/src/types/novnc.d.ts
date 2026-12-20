declare module '@novnc/novnc' {
  /** noVNC 没有随包提供类型声明，这里只声明本项目用到的部分。 */
  export default class RFB {
    constructor(target: HTMLElement, url: string, options?: Record<string, unknown>)
    scaleViewport: boolean
    resizeSession: boolean
    viewOnly: boolean
    focus(options?: FocusOptions): void
    disconnect(): void
    addEventListener(type: string, listener: (event: unknown) => void): void
    removeEventListener(type: string, listener: (event: unknown) => void): void
  }
}
