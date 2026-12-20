export type ThinkingOrbOptions = {
  state: 'idle' | 'thinking' | 'searching' | 'listening' | 'done' | 'error'
  size: number
  level?: { value: number }
  dots: number
  dotSize: number
  haptics: boolean
}
export function mountThinkingOrb(target: HTMLElement, options: ThinkingOrbOptions): {
  update(options: ThinkingOrbOptions): void
  destroy(): void
}
