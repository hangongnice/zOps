import { shallowRef } from 'vue'
export const question = shallowRef<{
  title: string
  text: string
  button: string
  danger: boolean
  done: (ok: boolean) => void
}>()
export function ask(title: string, text: string, button = '确认', danger = false) {
  return new Promise<boolean>((done) => {
    if (question.value) return done(false)
    question.value = { title, text, button, danger, done }
  })
}
export function decide(ok: boolean) {
  const q = question.value
  question.value = undefined
  q?.done(ok)
}
