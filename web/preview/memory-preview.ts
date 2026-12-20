/**
 * 记忆库布局预览入口（临时文件，验证完删除）。
 *
 * <p>做法：不改任何业务代码，只在 axios 适配器上拦一层假响应，
 * 于是 MemoryView 与五个子组件全部是真的，只有数据是假的。
 * 外壳照抄 BasicLayout 的几何（.app > .sidebar + .main > .sk-page），
 * 这样内容区宽度与线上完全一致，滚动测量才有意义。
 */
import { createApp, h } from 'vue'
import { createRouter, createMemoryHistory } from 'vue-router'
import { http } from '@/api/http'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { setTheme } from '@/composables/useTheme'
import { installElementPlus } from '@/plugins/element-plus'
import MemoryView from '@/views/agent/MemoryView.vue'
import { EVENTS, FAULTS, HOSTS, PREFERENCES, REVIEWS } from './memory-fixtures'

import 'element-plus/es/components/alert/style/css'
import 'element-plus/es/components/badge/style/css'
import 'element-plus/es/components/button/style/css'
import 'element-plus/theme-chalk/el-button-group.css'
import 'element-plus/es/components/card/style/css'
import 'element-plus/es/components/checkbox/style/css'
import 'element-plus/es/components/dialog/style/css'
import 'element-plus/es/components/divider/style/css'
import 'element-plus/es/components/drawer/style/css'
import 'element-plus/es/components/dropdown/style/css'
import 'element-plus/es/components/empty/style/css'
import 'element-plus/es/components/form/style/css'
import 'element-plus/es/components/form-item/style/css'
import 'element-plus/es/components/input/style/css'
import 'element-plus/es/components/loading/style/css'
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import 'element-plus/es/components/option/style/css'
import 'element-plus/es/components/option-group/style/css'
import 'element-plus/es/components/pagination/style/css'
import 'element-plus/es/components/progress/style/css'
import 'element-plus/es/components/popover/style/css'
import 'element-plus/es/components/radio/style/css'
import 'element-plus/es/components/radio-button/style/css'
import 'element-plus/es/components/radio-group/style/css'
import 'element-plus/es/components/select/style/css'
import 'element-plus/es/components/switch/style/css'
import 'element-plus/es/components/tag/style/css'
import 'element-plus/es/components/tooltip/style/css'
import 'element-plus/es/components/upload/style/css'

import '@/styles/theme.css'
import '@/styles/themes.css'
import '@/styles/motion.css'
import '@/styles/panel-skin.css'

type Body = { code: number; message: string; data: unknown }
const ok = (data: unknown): Body => ({ code: 0, message: 'ok', data })

function fakeResponse(url: string): Body {
  const path = url.split('?')[0]
  if (path === '/memory/faults') return ok(FAULTS)
  if (path === '/memory/my') return ok({ items: PREFERENCES })
  if (path === '/memory/environment') return ok(HOSTS)
  if (path === '/memory/access') return ok({ shared: true, teamId: null, canManage: true })
  if (path === '/memory/activity') return ok(EVENTS)
  if (path === '/memory/reviews') return ok(REVIEWS)
  if (/^\/memory\/faults\/\d+\/history$/.test(path)) {
    const id = Number(path.split('/')[3])
    return ok(EVENTS.filter(e => e.memoryId === id))
  }
  if (path === '/memory/recall-preview') {
    return ok([
      { id: 101, symptom: FAULTS[0].symptom, revision: 4, hostId: null, matchSource: 'FULLTEXT', matchedTerms: ['502', 'upstream timed out'] },
      { id: 102, symptom: FAULTS[1].symptom, revision: 2, hostId: 9, matchSource: 'KEYWORD', matchedTerms: ['复制延迟'] },
    ])
  }
  return ok(null)
}

http.defaults.adapter = async (config) => ({
  data: fakeResponse(config.url ?? ''),
  status: 200,
  statusText: 'OK',
  headers: {},
  config,
} as never)

useEdition().setPlatformMode('personal')
useActiveTeam().setActiveTeam(null)
setTheme('sunny')

const router = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/', name: 'memory', component: MemoryView },
    { path: '/diagnose', name: 'diagnose', component: { template: '<div />' } },
    { path: '/hosts/:id', name: 'host-detail', component: { template: '<div />' } },
    { path: '/script-library', name: 'script-library', component: { template: '<div />' } },
    { path: '/databases', name: 'databases', component: { template: '<div />' } },
  ],
})

const app = createApp({
  render: () => h('div', { class: 'app modern-layout' }, [
    h('aside', { class: 'sidebar' }),
    h('main', { class: 'main' }, [
      // BasicLayout 在页面之上还挂一条 56px 的工作区工具条（外加 7px 下边距），
      // 页面实际可用高度要减掉这一段，预览必须复刻，否则测出的高度偏乐观。
      h('header', { class: 'workspace-toolbar' }),
      h(MemoryView),
    ]),
  ]),
})
app.use(router)
installElementPlus(app)
app.mount('#app')
