export const phone = document.getElementById('phone')!
export const panel = document.getElementById('signin')!
export const loginBody = panel.querySelector('main')!
const template = document.querySelector<HTMLTemplateElement>('#login-fields')!

// 输入框不带 name，原生表单不发送数据。只有登录组件可调用认证接口。
function fields() {
  const form = template.content.firstElementChild!.cloneNode(true) as HTMLFormElement
  const fieldset = form.querySelector('fieldset')!
  const [personal, team] = form.querySelectorAll<HTMLButtonElement>('.tab')
  const address = form.querySelector<HTMLInputElement>('#session-address')!
  const prefix = form.querySelector<HTMLInputElement>('#session-prefix')!
  const username = form.querySelector<HTMLInputElement>('#session-user')!
  const password = form.querySelector<HTMLInputElement>('#session-password')!
  const remember = form.querySelector<HTMLInputElement>('[type=checkbox]')!
  const path = prefix.closest('label')!
  address.value = localStorage.getItem('v2.address') || ''
  prefix.value = localStorage.getItem('v2.prefix') ?? '/team-edition'
  remember.checked = localStorage.getItem('v2.keep') !== 'off'
  const keep = remember.closest('label')!
  keep.hidden = !('androidBridge' in window) || /^http:/i.test(address.value.trim())

  function choose(enterprise: boolean) {
    personal.setAttribute('aria-pressed', String(!enterprise))
    team.setAttribute('aria-pressed', String(enterprise))
    path.hidden = prefix.disabled = !enterprise
  }
  choose(localStorage.getItem('v2.mode') === 'enterprise')
  for (const tab of [personal, team]) tab.onclick = () => {
    if (tab.getAttribute('aria-pressed') === 'true') return
    choose(tab === team)
    password.value = ''
    form.dispatchEvent(new Event('spacechange'))
  }
  form.oninput = e => {
    if (e.target === address || e.target === username || e.target === prefix) password.value = ''
    if (e.target === address) keep.hidden = !('androidBridge' in window) || /^http:/i.test(address.value.trim())
  }
  form.onkeydown = e => {
    const field = e.target
    if (e.key !== 'Enter' || e.isComposing || e.keyCode === 229 ||
        !(field instanceof HTMLInputElement) || field.enterKeyHint !== 'next') return
    const inputs = Array.from(form.querySelectorAll<HTMLInputElement>('input:enabled:not([type=checkbox])'))
    const next = inputs[inputs.indexOf(field) + 1]
    if (!next) return
    e.preventDefault()
    next.focus()
  }

  // 用户在应用模块加载期间主动提交时，只记录一次意图，不复制凭据。
  let validUntil = 0
  let timeout: number
  const cancel = () => {
    if (!validUntil) return
    validUntil = 0
    clearTimeout(timeout)
    document.removeEventListener('visibilitychange', cancel)
    fieldset.disabled = false
    form.querySelector('.primary')!.textContent = '登录'
    form.removeAttribute('aria-busy')
  }
  form.onsubmit = e => {
    e.preventDefault()
    if (validUntil || document.hidden) return
    validUntil = performance.now() + 5000
    timeout = window.setTimeout(cancel, 5000)
    fieldset.disabled = true
    form.setAttribute('aria-busy', 'true')
    form.querySelector('.primary')!.textContent = '正在准备登录…'
    document.addEventListener('visibilitychange', cancel, { once: true })
  }
  function bind(login: () => void) {
    clearTimeout(timeout)
    document.removeEventListener('visibilitychange', cancel)
    form.onsubmit = e => {
      e.preventDefault()
      if (!document.hidden) login()
    }
    form.querySelector('#login-tail')!.replaceChildren()
    if (validUntil) {
      fieldset.disabled = false
      if (!document.hidden && performance.now() < validUntil && form.reportValidity()) login()
      else form.removeAttribute('aria-busy')
    }
  }
  return { form, fieldset, address, prefix, username, password, team, remember, keep, bind }
}

let first: ReturnType<typeof fields> | undefined
const start = window.setTimeout(() => {
  if (localStorage.getItem('v2.session') !== '1') {
    first = fields()
    loginBody.append(first.form)
  }
}, 0)

export function takeFields() {
  clearTimeout(start)
  const result = first ?? fields()
  first = undefined
  return result
}
