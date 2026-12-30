import { createApp } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import App from './App.vue'
import Home from './pages/Home.vue'
import Hosts from './pages/Hosts.vue'
import { terminalRouting } from './lib/terminals'
import { decide, question } from './lib/ui'

const routes = [
  { path: '/', component: Home },
  { path: '/hosts', component: Hosts },
  { path: '/host-edit/:id?', component: () => import('./pages/HostEditor.vue') },
  { path: '/resources/:id/:kind', component: () => import('./pages/Resources.vue') },
  { path: '/kube/:id?', component: () => import('./pages/Kube.vue') },
  { path: '/ops/:id/:kind', component: () => import('./pages/HostOps.vue') },
  { path: '/groups/:id?', component: () => import('./pages/Groups.vue') },
  { path: '/host/:id', component: () => import('./pages/Detail.vue') },
  { path: '/alert/:id', component: () => import('./pages/Alert.vue') },
  { path: '/inbox', component: () => import('./pages/Inbox.vue') },
  { path: '/review/:tid/:id', component: () => import('./pages/Review.vue') },
  { path: '/ai/:sid?', component: () => import('./pages/Assistant.vue') },
  { path: '/handoff/:id?', component: () => import('./pages/Handoff.vue') },
  { path: '/tools', component: () => import('./pages/Tools.vue') },
  { path: '/scripts/:id?', component: () => import('./pages/Scripts.vue') },
  { path: '/schedules/:id?', component: () => import('./pages/Schedules.vue') },
  { path: '/inspections/:id?', component: () => import('./pages/Inspections.vue') },
  { path: '/records', component: () => import('./pages/Records.vue') },
  { path: '/files/:id', component: () => import('./pages/Files.vue') },
  { path: '/terminal/:id', name: 'terminal', component: () => import('./pages/Terminal.vue') }
]
const router = createRouter({ history: createMemoryHistory(), routes })
router.beforeEach(() => {
  if (question.value) decide(false)
})
terminalRouting(router)
// 解析初始路由时先完成插件安装，表单在下一任务挂载。
const app = createApp(App).use(router)
setTimeout(() => app.mount('#app'), 0)
