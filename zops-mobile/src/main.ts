import { createApp } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import App from './App.vue'
import Home from './pages/Home.vue'
import HostEditor from './pages/HostEditor.vue'
import Hosts from './pages/Hosts.vue'
import Detail from './pages/Detail.vue'
import Alert from './pages/Alert.vue'
import Inbox from './pages/Inbox.vue'
import Review from './pages/Review.vue'
import Assistant from './pages/Assistant.vue'
import Handoff from './pages/Handoff.vue'
import Tools from './pages/Tools.vue'
import Records from './pages/Records.vue'
import Files from './pages/Files.vue'
import { terminalRouting } from './lib/terminals'
import { decide, question } from './lib/ui'
import './design.css'
import './style.css'
import './tools.css'
import './skins.css'

const routes = [
  { path: '/', component: Home },
  { path: '/hosts', component: Hosts },
  { path: '/host-edit/:id?', component: HostEditor },
  { path: '/resources/:id/:kind', component: () => import('./pages/Resources.vue') },
  { path: '/kube/:id?', component: () => import('./pages/Kube.vue') },
  { path: '/ops/:id/:kind', component: () => import('./pages/HostOps.vue') },
  { path: '/groups/:id?', component: () => import('./pages/Groups.vue') },
  { path: '/host/:id', component: Detail },
  { path: '/alert/:id', component: Alert },
  { path: '/inbox', component: Inbox },
  { path: '/review/:tid/:id', component: Review },
  { path: '/ai/:sid?', component: Assistant },
  { path: '/handoff/:id?', component: Handoff },
  { path: '/tools', component: Tools },
  { path: '/scripts/:id?', component: () => import('./pages/Scripts.vue') },
  { path: '/schedules/:id?', component: () => import('./pages/Schedules.vue') },
  { path: '/inspections/:id?', component: () => import('./pages/Inspections.vue') },
  { path: '/records', component: Records },
  { path: '/files/:id', component: Files },
  { path: '/terminal/:id', name: 'terminal', component: () => import('./pages/Terminal.vue') }
]
const router = createRouter({ history: createMemoryHistory(), routes })
router.beforeEach(() => {
  if (question.value) decide(false)
})
terminalRouting(router)
createApp(App).use(router).mount('#app')
