import './design.css'
import './style.css'
import './tools.css'
import './skins.css'
import { loginBody, takeFields } from './lib/loginFields'

void import('./main').catch(() => {
  const { form, password } = takeFields()
  password.value = ''
  form.remove()
  const retry = document.createElement('button')
  retry.className = 'btn primary full'
  retry.textContent = '应用未能加载，点击重试'
  retry.onclick = () => location.reload()
  loginBody.append(retry)
})
