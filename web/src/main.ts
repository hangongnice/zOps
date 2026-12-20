import { createApp } from 'vue'
import { createPinia } from 'pinia'

import App from './App.vue'
import router from './router'
import { installErrorTelemetry } from './utils/errorTelemetry'
import { installElementPlus } from './plugins/element-plus'

// 账号页只需要消息组件。其他控件随 BasicLayout 异步加载。
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import './styles/tokens.css'
import './styles/theme.css'
import './styles/themes.css'
import './styles/motion.css'
import './styles/entry.css'
import './styles/skins.css'
import { initMotion } from './ridge/motion'
import icons from './assets/ridge/icons.svg?raw'
// Only the statically bundled Lucide sprite is inserted. No API content is parsed here.
const svg = new DOMParser().parseFromString(icons,'image/svg+xml').documentElement
svg.setAttribute('style','position:absolute;width:0;height:0;overflow:hidden')
document.body.prepend(document.importNode(svg,true))
import { initTheme } from './composables/useTheme'
import { startAriaRefCleanup } from './utils/ariaRefs'
initTheme()
const cleanupMotion = initMotion()
if (import.meta.hot) import.meta.hot.dispose(cleanupMotion)
// Element Plus 卸载抽屉/表单项后会留下指向已删除节点的 aria 引用，这里延后清扫
startAriaRefCleanup()

const app = createApp(App)
installErrorTelemetry(app)

app.use(createPinia())
app.use(router)
// Element Plus 只注册用到的组件，不再整包引入（见 plugins/element-plus.ts）。
installElementPlus(app)

// 首次路由解析成功前保留 HTML 中的状态与重试按钮，避免空的 router-view 清掉提示。
router.isReady().then(() => {
  app.mount('#app')
  window.dispatchEvent(new Event('zops:started'))
}, () => window.dispatchEvent(new Event('zops:startup-failed')))
