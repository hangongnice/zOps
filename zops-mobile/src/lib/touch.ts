import { Capacitor, registerPlugin } from '@capacitor/core'

type TouchKind = 'select' | 'confirm'
const feedback = Capacitor.getPlatform() === 'android' && Capacitor.isPluginAvailable('TouchFeedback')
  ? registerPlugin<{ touch(o: { kind: TouchKind }): Promise<void> }>('TouchFeedback')
  : undefined

export function touch(kind: TouchKind): void {
  if (feedback && !document.hidden) void feedback.touch({ kind }).catch(() => {})
}
