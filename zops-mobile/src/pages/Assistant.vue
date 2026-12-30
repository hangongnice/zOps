<script setup lang="ts">
import { computed, nextTick, ref, watch, onBeforeUnmount, onMounted } from 'vue'
import { useRoute, useRouter, onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { Capacitor } from '@capacitor/core'
import { bridge } from '../lib/assistant/live'
import { buildSummaryMarkdown, buildFullMarkdown, downloadReport } from '../lib/assistant/exportReport'
import ReleaseAssist from '../components/assistant/ReleaseAssist.vue'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import HostRings from '../components/assistant/HostRings.vue'
import AiSheet from '../components/assistant/AiSheet.vue'
import SignalArt from '../components/assistant/SignalArt.vue'
import Composer from '../components/assistant/AssistantComposer.vue'
import ExpertBadge from '../components/assistant/ExpertBadge.vue'
import ChatThread from '../components/assistant/ChatThread.vue'
import SessionList from '../components/assistant/SessionList.vue'
import {
  api,
  auth,
  hosts,
  fleet,
  refreshing,
  errors,
  sync,
  tell,
  useLoad,
  useAction,
  hostName
} from '../lib/state'
import { ask } from '../lib/ui'
import { routeId, type EntityId } from '../lib/entityId'
import { same } from '../lib/rules'
import type { AgentSession } from '../lib/models'
import type { HostGroup } from '../lib/opsModels'
import ModelConnection from '../components/assistant/ModelConnection.vue'
import { opsShortcuts, THINK_OPTIONS } from '../lib/assistant/scenarios'
import {
  attachmentStatus,
  draftScope,
  formats,
  historyWindow,
  findTurns,
  displayTokens,
  scenes,
  type Format,
  type Expert,
  type Scene,
  type Workspace,
  type AiConfig,
  type Panel,
  type Attachment
} from '../lib/assistant/runtime'
import { useConversation } from '../lib/assistant/conversation'
import { drafts } from '../lib/assistant/drafts'
import { useFiles } from '../lib/assistant/attachments'
import { withLock } from '../lib/write'
import './assistant.css'

const route = useRoute(),
  router = useRouter(),
  sid = routeId(route.params.sid)
const initialHost = routeId(route.query.host),
  root = !sid && !initialHost
const {
  session,
  pending,
  turns,
  running,
  loading,
  elapsed,
  held,
  deciding,
  error,
  refresh,
  live,
  decide,
  handoff
} = useConversation(sid)
const { text: liveText, step, usage, fallback } = live
const { files, progress, processing, picker, attach, choose, retryParsing } = useFiles()
const { busy, error: problem, run } = useAction()
const question = ref(''),
  original = ref(''),
  enhanced = ref(''),
  enhancing = ref(false),
  more = ref(false)
const target = ref<EntityId | null>(initialHost),
  groupId = ref<EntityId | null>(null),
  workspace = ref<EntityId | null>(null)
const scene = ref<Scene>('DIAGNOSE'),
  collaborate = ref(false),
  expert = ref<Expert>()
const panel = ref<Panel>(),
  filter = ref(''),
  editor = ref<InstanceType<typeof Composer>>(),
  area = ref<HTMLElement>()
const focusMode = ref<Format>('standard'),
  level = ref(1),
  newer = ref(false)
const client = api(),
  member = auth.value!.me.id
const accountKey = 'assistant:' + client.base + ':' + member + ':'
const remembered = Number(localStorage.getItem(accountKey + 'level') ?? 1)
if (THINK_OPTIONS[remembered]) level.value = remembered
const cached = localStorage.getItem(accountKey + 'format')
if (cached === 'compact' || cached === 'detailed') focusMode.value = cached
watch(level, (n) => localStorage.setItem(accountKey + 'level', String(n)))
watch(focusMode, (n) => localStorage.setItem(accountKey + 'format', n))
const history = useLoad(() =>
  client.get<AgentSession[]>('/agent/sessions' + (workspace.value ? '?workspaceId=' + workspace.value : ''))
)
const groups = useLoad(() => client.get<HostGroup[]>('/host-groups'))
const spaces = useLoad(() => client.get<Workspace[]>('/workspaces'))
const experts = useLoad(() => client.get<Expert[]>('/agent/panel/roles'))
const config = useLoad(() => client.get<AiConfig>('/llm/my'))
const library = useLoad(() => client.get<{ items: Attachment[] }>('/attachments?page=0'), false)
const workName = computed(() => spaces.data.value?.find((w) => same(w.id, workspace.value))?.name || '未分组')
const selectedId = computed(() => (sid ? session.value?.hostId : target.value))
const selectedGroup = computed(() => (sid ? session.value?.groupId : groupId.value))
const currentGroup = computed(() => groups.data.value?.find((t) => same(t.id, selectedGroup.value)))
const current = computed(() => hosts.value.find((h) => same(h.id, selectedId.value)))
const monitor = computed(() => fleet.value?.hosts.find((h) => same(h.hostId, selectedId.value)))
const targetLabel = computed(() =>
  selectedGroup.value
    ? currentGroup.value?.name || '主机分组 #' + selectedGroup.value
    : selectedId.value
      ? hostName(selectedId.value)
      : sid
        ? '会话上下文'
        : '选择目标主机'
)
const selectedMode = computed(() => (sid ? session.value?.taskMode : scene.value))
const multi = computed(() => !!selectedGroup.value)
const latestReport = computed(() => turns.value.map(t => t.kind).lastIndexOf('report'))
const historyStart = ref(0)
const historyEnd = ref<number>()
watch([turns, focusMode], ([rows, mode], [old]) => {
  if (historyEnd.value != null && historyEnd.value >= rows.length) historyEnd.value = undefined
  const start = historyWindow(rows, rows.length, mode === 'compact')
  historyStart.value = old.length ? Math.min(historyStart.value, start) : start
})
const tools = computed(() => turns.value.flatMap((turn, i) => (turn.kind === 'tool' ? [{ turn, i }] : [])))
const recent = computed(() => history.data.value || [])
const cfg = computed(() => config.data.value)
const model = computed(
  () => cfg.value?.model || cfg.value?.freeModel?.model || session.value?.modelUsed || ''
)
const modelIssue = computed(() =>
  cfg.value?.hasKey === false && !cfg.value?.freeModel?.usingFree
    ? '请在模型设置中添加个人 API Key 并选择模型。'
    : ''
)
const modeLabel = computed(() =>
  selectedMode.value === 'MATERIAL'
    ? '只读解读'
    : selectedMode.value === 'DEPLOY'
      ? scenes.DEPLOY
      : scenes.DIAGNOSE
)
const deployed = computed(() => selectedMode.value === 'DEPLOY')
const readonly = computed(
  () =>
    !!sid &&
    (session.value?.taskMode === 'MATERIAL' ||
      (!selectedId.value && !selectedGroup.value) ||
      !session.value?.taskMode)
)
const locked = computed(
  () => busy.value || deciding.value || held.value || enhancing.value || !!progress.value
)
const blocked = computed(
  () =>
    locked.value ||
    processing.value ||
    !!modelIssue.value ||
    !!error.value ||
    !!config.loading.value ||
    running.value ||
    readonly.value ||
    (!current.value && !currentGroup.value)
)
const expertName = computed(
  () =>
    expert.value?.name || ((sid ? session.value?.collabMode === 'PANEL' : collaborate.value) ? '专家团' : '')
)
const undo = computed(() => !!original.value && enhanced.value === question.value)
const usageLabel = computed(() =>
  usage.value?.contextWindow
    ? Math.round((100 * usage.value.contextTokens) / usage.value.contextWindow) + '%'
    : ''
)
const canSearch = computed(() => {
  const v = cfg.value
  if (!v?.webSearchSupported) return false
  const allowed = (id: EntityId) => {
    const h = hosts.value.find((x) => same(x.id, id))
    return (
      h &&
      (h.teamId && v.webSearchTeams
        ? v.webSearchTeams[h.teamId]?.allowed
        : (v.webSearchMasterEnabled ?? v.webSearchEnabled))
    )
  }
  return currentGroup.value
    ? currentGroup.value.hostIds.length > 0 && currentGroup.value.hostIds.every(allowed)
    : !!selectedId.value && !!allowed(selectedId.value)
})
const searching = computed(
  () => !!canSearch.value && !!(cfg.value?.webSearchPreference ?? cfg.value?.webSearchEnabled)
)
const shown = computed(() => opsShortcuts.slice(0, more.value ? undefined : 4))
const matching = (...items: unknown[]) =>
  items.join(' ').toLowerCase().includes(filter.value.trim().toLowerCase())
const matches = computed(() =>
  recent.value.filter((x) => matching(x.title, x.hostId ? hostName(x.hostId) : ''))
)
const sheetLimit = ref(40)
watch([panel, filter], () => { sheetLimit.value = 40 })
const found = computed(() => findTurns(turns.value, filter.value, sheetLimit.value))
const visibleHosts = computed(() => {
  const q = filter.value.trim().toLowerCase()
  return q ? hosts.value.filter(h => [h.name, h.host, h.env].some(v => v?.toLowerCase().includes(q))) : hosts.value
})
const visibleExperts = computed(() =>
  (experts.data.value || []).filter((x) => matching(x.name, x.key, x.description))
)
const sheetTitle: Record<Panel, string> = {
  release: 'AI 编排项目上线',
  target: '选择运维对象',
  context: '排查上下文',
  history: '历史会话',
  find: '查找会话内容',
  workspace: '会话工作区',
  model: '模型与会话偏好',
  thinking: '思考与显示',
  expert: '选择运维专家',
  mode: '操作模式',
  files: '添加附件',
  tools: '执行记录',
  more: '会话工具',
  help: '操作指引',
  search: '智能搜索'
}
let disposed = false,
  opening = false
watch(
  hosts,
  (v) => {
    if (!sid && !target.value && !groupId.value && !question.value && v.length) target.value = v[0].id
  },
  { immediate: true }
)
const draftKey = computed(() => sid && !session.value ? null :
  draftScope(client.base, member, sid, selectedId.value, selectedGroup.value))
watch(draftKey, key => {
  if (!key || !client.active) return
  original.value = enhanced.value = ''
  const saved = drafts.get(key)
  held.value = saved?.uncertain ?? false
  question.value = saved?.text || ''
  if (question.value) tell(held.value ? '已保留待核对文字，请先核对原会话，勿重复提交' :
    '已恢复本次登录的文字草稿，请核对目标、模式和附件')
}, { immediate: true })
watch(question, text => {
  const key = draftKey.value
  if (!key || !client.active) return
  if (text.trim()) drafts.set(key, { text, uncertain: held.value })
  else drafts.delete(key)
}, { flush: 'sync' })
watch(held, uncertain => {
  const saved = draftKey.value && drafts.get(draftKey.value)
  if (saved) saved.uncertain = uncertain
}, { flush: 'sync' })
watch(workspace, () => history.refresh())
watch(session, (s) => {
  if (s?.activeExpertKey && !expert.value)
    expert.value = experts.data.value?.find((e) => e.key === s.activeExpertKey)
})
function pickFromDevice() {
  hide()
  picker.value?.click()
}
function jumpToTool(index: number) {
  if (focusMode.value === 'compact') focusMode.value = 'standard'
  locate('step', index)
}
function refreshPage() {
  hide()
  void reload()
}
function show(p: Panel) {
  panel.value = p
  filter.value = ''
  if (p === 'files') void library.refresh()
}
function hide() {
  panel.value = undefined
}
function chooseWorkspace(id: EntityId | null) {
  workspace.value = id
  hide()
}
async function setTarget(h: EntityId | null, g: EntityId | null = null) {
  if (locked.value) return
  hide()
  if (String(h) === String(target.value) && String(g) === String(groupId.value)) return
  if ((question.value.trim() || files.value.length) &&
      !(await ask('切换排查目标？', '当前文字草稿仅在本次登录期间按目标保留，附件需重新选择。', '切换目标'))) return
  if (disposed || locked.value) return
  files.value = []
  target.value = h
  groupId.value = g
}
function selectHost() {
  if (sid) show('context')
  else show('target')
}
function inspect() {
  hide()
  if (selectedGroup.value) router.push('/groups/' + selectedGroup.value)
  else if (selectedId.value) router.push('/host/' + selectedId.value)
  else show('target')
}
function newSession() {
  if (locked.value) return
  hide()
  if (sid) {
    router.push(selectedId.value ? '/ai?host=' + selectedId.value : '/ai')
    return
  }
  if (question.value.trim() || files.value.length) {
    void ask('新建会话？', '当前草稿会清空，已上传的文件保留在附件库。', '新建会话').then((ok) => {
      if (ok) clearDraft()
    })
  } else clearDraft()
}
function clearInput() {
  question.value = original.value = enhanced.value = ''
  files.value = []
}
async function discardInput() {
  hide()
  if (locked.value || !(await ask('清空当前草稿？', '清空未发送的文字与附件选择，附件库原件保留。', '清空'))) return
  if (!disposed) clearInput()
}
function clearDraft() {
  clearInput()
  collaborate.value = false
  expert.value = undefined
  scene.value = 'DIAGNOSE'
  problem.value = ''
  held.value = false
  editor.value?.focus()
}
function openSession(s: AgentSession) {
  hide()
  if (same(s.id, sid)) return
  if (sid) router.replace('/ai/' + s.id)
  else router.push('/ai/' + s.id)
}
async function enterMode(mode: Scene) {
  if (sid || locked.value) return false
  if (scene.value !== mode) {
    if (
      mode === 'DEPLOY' &&
      !(await ask(
        '切换到授权部署模式？',
        '该模式允许在已授权的目标上执行变更，实际操作遵循账号和主机审批策略。切换模式不会提交任务。',
        '切换模式',
        true
      ))
    )
      return false
    if (disposed) return false
    scene.value = mode
    if (mode === 'DIAGNOSE' && expert.value?.taskMode === 'DEPLOY') {
      expert.value = undefined
      collaborate.value = false
    }
  }
  hide()
  return true
}
async function pickExpert(v?: Expert, team = false) {
  if (sid && session.value?.collabMode !== 'PANEL') {
    tell('当前是单智能体会话，请新建会话后选择专家')
    return
  }
  if (v?.taskMode === 'DEPLOY' && !deployed.value) {
    if (sid || !(await enterMode('DEPLOY'))) return
  }
  expert.value = v
  collaborate.value = team || !!v
  hide()
}
async function selectScene(v: (typeof opsShortcuts)[number], fromShortcut = false) {
  if (locked.value) return
  if (sid) {
    if (!!v.deploy !== deployed.value) {
      tell('当前会话模式固定，请新建匹配的会话')
      return
    }
  }
  const originalDraft = question.value
  if (originalDraft.trim() && !fromShortcut &&
      !opsShortcuts.some(item => item.prompt === originalDraft) &&
      !(await ask('替换当前草稿？', '将用场景模板替换已输入的文字。', '替换'))) return
  if (disposed || locked.value || question.value !== originalDraft) return
  if (!sid && !(await enterMode(v.deploy ? 'DEPLOY' : 'DIAGNOSE'))) return
  if (disposed) return
  question.value = v.prompt
  await nextTick()
  editor.value?.focus()
}
function draft(text: string) {
  if (locked.value || readonly.value) return
  question.value += (question.value ? '\n' : '') + text
  nextTick(() => editor.value?.focus())
}
async function enhance() {
  if (undo.value) {
    question.value = original.value
    original.value = ''
    return
  }
  const raw = question.value
  if (!raw.trim() || locked.value) return
  if (!(await ask('润色问题描述？', '将草稿交给当前模型润色，不会运行排查任务。', '润色'))) return
  enhancing.value = true
  try {
    const r = await client.post<{ text: string }>('/agent/enhance', { text: raw }, 70000)
    if (r.text?.trim() && question.value === raw && !disposed) {
      original.value = raw
      question.value = enhanced.value = r.text
    }
  } catch (e) {
    tell(e instanceof Error ? e.message : '润色失败，请重试')
  } finally {
    enhancing.value = false
  }
}
function applyModelConfig(value: AiConfig) {
  config.data.value = value
  const index = THINK_OPTIONS.findIndex(o => o.value === value.effort)
  if (index >= 0) level.value = index
}
async function savePreference() {
  if (locked.value || running.value || !canSearch.value) return
  if (!(await ask('更改智能搜索偏好？', (searching.value ? '关闭' : '开启') + '智能搜索并同步到网页版。', '确认更改'))) return
  hide()
  await run(async () => {
    config.data.value = await client.post<AiConfig>('/llm/my/web-search', { enabled: !searching.value })
    tell('账号偏好已更新')
  })
}
function useAttachment(f: Attachment) {
  if (!f.bound && f.parseStatus === 'OK') {
    attach(f)
    hide()
  }
}
async function reload() {
  if (sid) {
    await refresh()
    if (!error.value) held.value = false
  } else await Promise.all([history.refresh(), groups.refresh(), config.refresh(), sync()])
}
const outgoing = ref('')
if (sid && route.query.compose === '1') {
  const stop = watch(
    editor,
    (value) => {
      if (value) {
        stop()
        nextTick(() => value.focus())
      }
    },
    { flush: 'post' }
  )
}
function send() {
  if (blocked.value || disposed) return
  void run(async () => {
    const msg = question.value.trim(),
      h = selectedId.value || null,
      g = selectedGroup.value || null
    if (
      !msg ||
      running.value ||
      held.value ||
      processing.value ||
      progress.value ||
      readonly.value ||
      error.value ||
      modelIssue.value
    )
      return
    if (msg.length > 20000) throw Error('问题不能超过 20000 个字符')
    if (!current.value && !currentGroup.value) throw Error('请重新选择目标主机')
    const mem = currentGroup.value?.hostIds || []
    if (g && (!mem.length || mem.some((i) => !hosts.value.some((x) => same(i, x.id)))))
      throw Error('请先核对分组成员和访问权限')
    const selected = targetLabel.value
    if (deployed.value) {
      const context = g
        ? selected + ' · ' + mem.length + ' 台\n' + mem.map((k) => hostName(k) + ' #' + k).join('、')
        : selected + ' · #' + h + ' · ' + (current.value?.env || current.value?.host || '')
      const details = [
        context,
        modeLabel.value +
          ' · ' +
          (model.value || '平台模型') +
          (expertName.value ? ' · ' + expertName.value : ''),
        files.value.length ? '附件：' + files.value.map((f) => f.fileName).join('、') : '',
        msg
      ]
        .filter(Boolean)
        .join('\n\n')
      if (!(await ask('提交授权部署任务？', details, '确认提交部署', true)) || disposed) return
    }
    const keepFocus = editor.value?.focused()
    const draftBeforeSend = question.value
    outgoing.value = msg
    if (sid) {
      question.value = ''
      nextTick(jump)
    }
    let started = sid
    async function openStarted(focus: boolean) {
      opening = true
      try {
        const next = '/ai/' + started + (focus ? '?compose=1' : '')
        await (root ? router.push(next) : router.replace(next))
      } finally {
        opening = false
      }
    }
    const mode = selectedMode.value
    const collab = sid ? session.value?.collabMode || 'SOLO' : collaborate.value ? 'PANEL' : 'SOLO'
    const post = async () => {
      if (g) {
        const fresh = (await client.get<HostGroup[]>('/host-groups')).find((x) => same(x.id, g))
        if (
          !fresh ||
          fresh.name !== selected ||
          fresh.hostIds.map(String).sort().join() !== mem.map(String).sort().join()
        )
          throw Error('分组成员已变化，请刷新后重新核对')
      }
      if (!started) {
        const created = await client.post<AgentSession>('/agent/sessions', {
          hostId: h,
          groupId: g,
          taskMode: mode,
          collabMode: collab,
          workspaceId: workspace.value
        })
        if (
          !routeId(created.id) ||
          (h && !same(created.hostId, h)) ||
          (g && !same(created.groupId, g)) ||
          (created.taskMode && created.taskMode !== mode) ||
          (created.collabMode && created.collabMode !== collab)
        )
          throw Error('服务返回的目标或模式不匹配，未发送问题')
        started = created.id
      }
      if (disposed || !client.active) return
      const images = files.value.flatMap((f) => (f.image ? [f.image] : []))
      const r = await client.post<{ accepted: boolean; sessionId?: EntityId }>(
        '/agent/sessions/' + started + '/chat',
        {
          message: msg,
          hostId: h,
          groupId: g,
          expectedGroupHosts: g ? mem : undefined,
          thinkingLevel: THINK_OPTIONS[level.value].value,
          expertKeys: expert.value ? [expert.value.key] : null,
          attachmentIds: files.value.length ? files.value.map((f) => f.id) : null,
          images: images.length ? images : null
        }
      )
      if (!r?.accepted || (r.sessionId && !same(started, r.sessionId)))
        throw Error('未收到任务受理回执，请核对原会话')
    }
    try {
      if (h) await withLock('HOST', h, '正在提交诊断', post)
      else await withLock('GROUP', g!, '正在提交分组任务', post)
      if (disposed) return
      if (!sid) question.value = ''
      original.value = enhanced.value = ''
      files.value = []
      if (!sid) {
        await openStarted(!!keepFocus)
      } else {
        await refresh()
        jump()
      }
    } catch (e) {
      if (disposed || !client.active) return
      if (!sid && started) {
        // 创建成功但发送回执不明，文字只能在同一会话和目标下恢复。
        drafts.set(draftScope(client.base, member, started, h, g), { text: draftBeforeSend, uncertain: true })
        clearInput()
        await openStarted(false)
        tell('提交结果待核对，已打开原会话')
        return
      }
      if (sid) {
        held.value = true
        if (!question.value) question.value = draftBeforeSend
      }
      throw e
    } finally {
      outgoing.value = ''
    }
  })
}
const follow = ref(true)
let main: HTMLElement | undefined
let observer: ResizeObserver | undefined
let frame = 0
function followBottom() {
  if (!main || frame || !follow.value) return
  frame = requestAnimationFrame(() => {
    frame = 0
    if (main && follow.value && main.scrollHeight - main.clientHeight - main.scrollTop > 1)
      main.scrollTop = main.scrollHeight
  })
}
function checkScroll() {
  if (!main) return
  follow.value = historyEnd.value == null && main.scrollHeight - main.clientHeight - main.scrollTop < 65
  if (follow.value) newer.value = false
}
async function exportSession(summary: boolean) {
  if (!session.value || !sid) return
  const content = {
    hostLabel: targetLabel.value,
    model: session.value.modelUsed || '',
    msgs: turns.value,
    running: running.value
  }
  const text = summary ? buildSummaryMarkdown(content) : buildFullMarkdown(content)
  const name = 'zOps-' + sid + (summary ? '-摘要' : '-记录') + '.md'
  if (
    !(await ask(
      '保存到手机？',
      name + '\n请妥善保管文件。内容可能包含主机信息、命令和输出片段。',
      '选择保存位置'
    ))
  )
    return
  hide()
  try {
    if (Capacitor.isNativePlatform()) await bridge.saveText({ name, text })
    else downloadReport(name, text)
    tell('已导出 ' + name)
  } catch (e) {
    tell(e instanceof Error ? e.message : '导出失败')
  }
}
function jump() {
  historyEnd.value = undefined
  historyStart.value = historyWindow(turns.value, turns.value.length, focusMode.value === 'compact')
  follow.value = true
  newer.value = false
  nextTick(followBottom)
}
function loadLater() {
  if (historyEnd.value == null) return
  const end = historyWindow(turns.value, historyEnd.value, focusMode.value === 'compact', true)
  historyEnd.value = end < turns.value.length ? end : undefined
  nextTick(() => {
    if (!disposed && main) main.scrollTop += main.clientHeight * 0.6
  })
}
async function loadEarlier() {
  if (!main) return
  const previous = main.scrollHeight - main.scrollTop
  follow.value = false
  historyStart.value = historyWindow(turns.value, historyStart.value, focusMode.value === 'compact')
  await nextTick()
  if (!disposed) main.scrollTop = main.scrollHeight - previous - main.clientHeight * 0.6
}
function locate(kind: 'report' | 'step' | 'turn', index: number, match = '') {
  if (index < 0) return
  hide()
  follow.value = false
  // 远距离定位只挂载命中点前后的记录，不渲染到末尾的全部对话。
  if (index < historyStart.value || index >= (historyEnd.value ?? turns.value.length)) {
    const compact = focusMode.value === 'compact'
    historyStart.value = historyWindow(turns.value, index, compact)
    const end = historyWindow(turns.value, index + 1, compact, true)
    historyEnd.value = end < turns.value.length ? end : undefined
  }
  nextTick(() => {
    if (disposed) return
    const e = document.getElementById(kind + '-' + index)
    if (!e) return
    if (e instanceof HTMLDetailsElement) e.open = true
    let target = e
    if (match) {
      const walker = document.createTreeWalker(e, NodeFilter.SHOW_TEXT)
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const offset = node.textContent?.indexOf(match) ?? -1
        if (offset < 0 || !node.parentElement) continue
        target = node.parentElement
        const fold = target.closest('details')
        if (fold) fold.open = true
        if (target.tagName === 'PRE') {
          const range = document.createRange()
          range.setStart(node, offset)
          range.setEnd(node, offset + match.length)
          target.scrollTop += range.getBoundingClientRect().top - target.getBoundingClientRect().top - target.clientHeight / 2
        }
        break
      }
      target.classList.add('found-turn')
      window.setTimeout(() => target.classList.remove('found-turn'), 1800)
    }
    target.scrollIntoView({ block: 'center' })
    checkScroll()
  })
}
function openHit(index: number, match: string) {
  const kind = turns.value[index]?.kind
  if (kind === 'tool' && focusMode.value === 'compact') focusMode.value = 'standard'
  locate(kind === 'report' ? 'report' : kind === 'tool' ? 'step' : 'turn', index, match)
}
watch(
  [() => turns.value.length, liveText, () => pending.value?.callId],
  () => {
    if (!sid) return
    if (!follow.value) newer.value = true
    else followBottom()
  },
  { flush: 'post' }
)
onMounted(() => {
  main = area.value?.querySelector('main') || undefined
  main?.addEventListener('scroll', checkScroll, { passive: true })
  if (sid && main) {
    observer = new ResizeObserver(followBottom)
    observer.observe(main)
    followBottom()
  }
})
function confirmLeavingDraft() {
  if (!auth.value || opening) return true
  if (busy.value || progress.value || enhancing.value || deciding.value) {
    tell('请等待当前请求完成')
    return false
  }
  if (question.value.trim() || files.value.length)
    return ask('离开当前草稿？', '文字草稿仅保留到退出账号或关闭应用，返回同一目标或会话时恢复。附件需重新选择。', '离开')
  return true
}
onBeforeRouteLeave(confirmLeavingDraft)
onBeforeRouteUpdate(confirmLeavingDraft)
onBeforeUnmount(() => {
  disposed = true
  cancelAnimationFrame(frame)
  observer?.disconnect()
  main?.removeEventListener('scroll', checkScroll)
})
</script>
<template>
  <div ref="area" class="ai-page" :class="{ 'in-chat': sid, 'is-deploy': deployed }">
    <Frame
      title="运维助手"
      assistant
      :tab="root ? '/ai' : undefined"
      :loading="!session && loading"
      :error="error || problem"
      :refresh="error || problem ? reload : undefined"
    >
      <template #right>
        <button class="head-icon" aria-label="历史会话" @click="show('history')">
          <I name="history" :n="19" />
        </button>
        <button class="head-icon" aria-label="更多会话操作" @click="show('more')">
          <I name="circle-ellipsis" :n="19" />
        </button>
        <button class="new-chat" aria-label="新建会话" @click="newSession" :disabled="locked">
          <svg
            width="17"
            height="17"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-width="1.7"
          >
            <path
              d="M12 4H5a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h13a2 2 0 0 0 2-2v-7M15 3l6 6M10 14l3-1 9-9-2-2-9 9-1 3z"
            /></svg
          ><span>新建会话</span>
        </button>
      </template>
      <div class="ai-targets">
        <button
          class="target-picker"
          :aria-label="sid ? '查看排查上下文' : '选择主机开始排查'"
          @click="selectHost"
        >
          <I :name="multi ? 'folder-tree' : 'server'" :n="16" /><span class="cut">{{ targetLabel }}</span
          ><I name="chevron-down" :n="13" />
        </button>
        <button v-if="!sid" class="space-picker" @click="show('workspace')">
          <I name="folder" :n="16" /><span class="cut">{{ workName }}</span
          ><I name="chevron-down" :n="13" />
        </button>
        <button v-else class="space-picker mode-badge" @click="show('context')">
          <I :name="deployed ? 'shield-alert' : 'shield-check'" :n="15" />{{ modeLabel
          }}<I name="chevron-down" :n="12" />
        </button>
      </div>
      <template v-if="!sid">
        <section class="ai-section ai-hero">
          <button class="mode-band" @click="show('mode')" :disabled="locked">
            <SignalArt />
            <b
              ><I :name="deployed ? 'shield-alert' : 'shield-check'" :n="17" />{{ modeLabel }}模式
              <I name="chevron-down" :n="13"
            /></b>
            <small>{{ deployed ? '执行需遵循主机权限和审批策略' : '需要变更时，请先切换到部署模式' }}</small>
          </button>
          <div v-if="!current && !currentGroup" class="inline-notice">
            <span>{{
              refreshing
                ? '正在加载可用主机…'
                : errors.find((e) => e.startsWith('资产')) || '选择本次任务要操作的主机。'
            }}</span
            ><button class="text-link" @click="show('target')">选择主机</button>
          </div>
          <button class="inline-notice" v-if="modelIssue || config.error.value" @click="show('model')">
            {{ modelIssue || '暂时无法读取模型配置，点此重试' }}<I name="chevron-right" :n="14" />
          </button>
          <div class="hero-slot" id="ai-hero-slot"></div>
          <div class="section-heading">
            <h2>常用运维任务</h2>
            <span class="scene-note">仅填入草稿</span>
            <button class="text-link" :aria-expanded="more" @click="more = !more">
              {{ more ? '收起场景' : '全部场景' }}<I :name="more ? 'chevron-up' : 'chevron-down'" :n="14" />
            </button>
          </div>
          <div class="scene-grid">
            <button
              class="scene-btn"
              v-for="s in shown"
              :key="s.label"
              :disabled="locked"
              @click="selectScene(s)"
            >
              <svg
                width="19"
                height="19"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.7"
                stroke-linecap="round"
                stroke-linejoin="round"
              >
                <path v-for="d in s.paths" :d="d" />
              </svg>
              <strong>{{ s.label }}</strong>
              <span class="scene-kind" :class="{ 'change-task': s.deploy }">{{ s.deploy ? '部署' : '只读' }}</span>
              <small>{{ s.detail }}</small>
            </button>
          </div>
          <button class="release-link" v-if="current" :disabled="locked" @click="show('release')">
            <I name="rocket" :n="18" />AI 编排项目上线<I name="chevron-right" :n="15" />
          </button>
        </section>
        <HostRings
          :host="monitor"
          :label="targetLabel"
          :multi="multi"
          :loading="refreshing"
          @refresh="sync"
          @open="inspect"
        />
        <section class="ai-section ai-recent">
          <header>
            <h2>历史会话</h2>
            <button class="text-link" @click="show('history')">
              全部 <I name="chevron-right" :n="14" />
            </button>
          </header>
          <SessionList :sessions="recent.slice(0, 3)" :current="sid" @pick="openSession" />
          <p class="ai-muted" v-if="!recent.length">
            {{ history.loading.value ? '读取中…' : history.error.value || '暂无历史会话' }}
          </p>
        </section>
        <section class="ai-section ai-rail-actions">
          <button @click="show('expert')"><I name="users-round" :n="17" />专家团</button
          ><button @click="show('model')"><I name="settings-2" :n="17" />模型设置</button>
        </section>
      </template>
      <template v-else-if="session">
        <div class="chat-title">
          <div class="title-line">
            <button class="active-thread cut" @click="show('history')">
              {{ session.title || '排查记录' }}
            </button>
            <button class="text-link" v-if="tools.length" @click="show('tools')">
              <I name="list-check" :n="15" />执行记录 {{ tools.length }}
            </button>
            <button
              v-if="latestReport >= 0"
              class="text-link"
              @click="locate('report', latestReport)"
            >
              结论 <I name="arrow-down" :n="13" />
            </button>
          </div>
        </div>
        <button v-if="historyStart" class="text-link full load-older" @click="loadEarlier">
          <I name="chevron-up" :n="15" />加载更早记录（剩余 {{ historyStart }} 条）
        </button>
        <ChatThread
          :turns="turns"
          :start="historyStart"
          :end="historyEnd"
          :last="latestReport"
          @later="loadLater"
          :format="focusMode"
          :pending="pending"
          :running="running"
          :busy="locked"
          :team="!!auth?.enterprise"
          :host="targetLabel"
          :text="historyEnd ? '' : liveText"
          :step="step"
          :fallback="fallback"
          :elapsed="elapsed"
          :readonly="readonly"
          @handoff="handoff"
          @draft="draft"
          @decision="decide"
          @tools="show('tools')"
        />
        <div class="my-msg" role="status" v-if="outgoing">
          {{ outgoing }}<small class="block">发送中…</small>
        </div>
        <button v-if="!follow" class="newer" @click="jump">
          <I name="arrow-down" :n="15" />
          {{ pending ? '查看待确认操作' : newer ? '有新消息 · 查看最新' : '回到最新' }}
        </button>
        <p v-if="held" class="inline-notice">
          操作回执待核对，勿重复提交。<button class="text-link" @click="reload">核对记录</button>
        </p>
      </template>
      <template #bottom v-if="sid && session">
        <div id="ai-chat-slot"></div>
      </template>
    </Frame>
    <Teleport v-if="area && (!sid || session)" defer :to="sid ? '#ai-chat-slot' : '#ai-hero-slot'">
      <div v-if="readonly && !running" class="ai-readonly">
        该会话仅供查阅 <button class="text-link" @click="newSession">新建会话</button>
      </div>
      <Composer
        v-else
        ref="editor"
        v-model="question"
        :chat="!!sid"
        :running="running"
        :mode="selectedMode || 'DIAGNOSE'"
        :model="model"
        :level="THINK_OPTIONS[level].label"
        :expert="expertName"
        :files="files"
        :progress="progress"
        :blocked="blocked"
        :speech="cfg?.speechEnabled === true && cfg?.speechKeyConfigured !== false"
        :loading-speech="config.loading.value"
        :sending="!!outgoing"
        :disabled="busy || enhancing || deciding"
        :search="searching"
        :enhancing="enhancing"
        :undo="undo"
        :usage="usageLabel"
        @show="show"
        @send="send"
        @stop="decide('stop')"
        @enhance="enhance"
        @retry-parsing="retryParsing"
        @remove="files.splice($event, 1)"
        @scene="selectScene($event, true)"
      />
    </Teleport>
    <input
      ref="picker"
      type="file"
      multiple
      hidden
      @change="choose"
      accept=".txt,.log,.conf,.cfg,.ini,.yaml,.yml,.json,.xml,.md,.csv,.env,.sh,.py,.js,.ts,.java,.sql,.html,.rtf,.doc,.docx,.pdf,.xls,.xlsx,.ppt,.pptx,.odt,.ods,.odp,.zip,.rar,.7z,.tar,.gz,.png,.jpg,.jpeg,.webp,.gif"
    />
    <AiSheet v-if="panel" :key="panel" :title="sheetTitle[panel]" @close="hide">
      <label class="search" v-if="['expert', 'history', 'target', 'find'].includes(panel)"
        ><I name="search" :n="17" /><input
          type="search"
          v-model="filter"
          :aria-label="panel === 'find' ? '会话关键词' : '搜索' + sheetTitle[panel]"
          :maxlength="panel === 'find' ? 120 : undefined"
          :placeholder="
            panel === 'find' ? '搜索提问、回答、命令与报告' : panel === 'target' ? '搜索主机、地址或分组' : panel === 'history' ? '搜索会话或主机' : '搜索专家'
          "
      /></label>
      <template v-if="panel === 'target'">
        <div class="section-heading">
          <h3>主机 · {{ visibleHosts.length }}</h3>
          <button class="text-link" @click="sync" :disabled="refreshing">刷新</button>
        </div>
        <button
          v-for="h in visibleHosts.slice(0, sheetLimit)"
          :key="h.id"
          class="pick-row"
          :class="{ active: same(h.id, target) }"
          @click="setTarget(h.id)"
        >
          <I name="server" :n="17" /><span class="grow"
            ><b>{{ h.name }}</b
            ><small class="block">{{ h.host }}:{{ h.port }} · {{ h.env || '未标环境' }}</small></span
          ><I v-if="same(h.id, target)" name="check" :n="16" />
        </button>
        <button v-if="visibleHosts.length > sheetLimit" class="text-link full" @click="sheetLimit += 40">
          加载更多主机（已显示 {{ sheetLimit }} / {{ visibleHosts.length }}）
        </button>
        <p class="ai-muted" v-if="!visibleHosts.length">
          {{ errors.find((e) => e.startsWith('资产')) || '没有匹配的主机' }}
        </p>
        <button class="text-link" @click="router.push('/host-edit')">
          <I name="plus" :n="15" />添加主机
        </button>
        <h3>分组与集群</h3>
        <button
          class="pick-row"
          v-for="g in groups.data.value?.filter((x) => matching(x.name))"
          :key="g.id"
          :class="{ active: same(g.id, groupId) }"
          :disabled="!g.hostIds.length"
          @click="setTarget(null, g.id)"
        >
          <I name="folder-tree" /><span class="grow">{{ g.name }}</span
          ><small>{{ g.hostIds.length }} 台</small>
        </button>
        <p class="ai-muted" v-if="!groups.data.value?.length">{{ groups.error.value || '暂无可用分组' }}</p>
      </template>
      <template v-if="panel === 'context'">
        <HostRings
          :host="monitor"
          :label="targetLabel"
          :multi="multi"
          :loading="refreshing"
          @refresh="sync"
          @open="inspect"
        />
        <p class="ai-muted">{{ modeLabel }} · {{ session?.modelUsed || model || '模型未记录' }}</p>
        <p v-if="usage?.contextWindow">
          上下文用量 {{ displayTokens(usage.contextTokens) }} / {{ displayTokens(usage.contextWindow) }} ·
          {{ usageLabel }}
        </p>
        <button class="pick-row" @click="show('history')"><I name="history" />历史会话</button>
        <button class="pick-row" @click="show('model')"><I name="settings-2" />模型设置</button>
      </template>
      <template v-if="panel === 'find'">
        <p class="ai-muted" role="status">{{ !filter.trim() ? '输入关键词，查找本次会话已保存的内容。' :
          found.count ? '找到 ' + found.count + ' 条记录，按时间从新到旧排列' : '没有找到匹配的记录' }}</p>
        <button v-for="hit in found.hits" :key="hit.index" class="pick-row find-row"
          @click="openHit(hit.index, hit.match)">
          <span class="grow"><small class="block">{{ hit.label }}</small>{{ hit.before }}<mark>{{ hit.match }}</mark>{{ hit.after }}</span>
          <I name="chevron-right" :n="16" />
        </button>
        <button v-if="found.count > found.hits.length" class="text-link full" @click="sheetLimit += 40">
          加载更多匹配记录
        </button>
      </template>
      <template v-if="panel === 'history'">
        <div class="section-heading">
          <span class="ai-muted">{{ matches.length }} 条会话</span
          ><button class="text-link" @click="history.refresh()">刷新</button>
        </div>
        <SessionList :sessions="matches" :current="sid" @pick="openSession" />
        <p class="ai-muted" v-if="!matches.length">{{ history.error.value || '暂无匹配的会话' }}</p>
      </template>
      <template v-if="panel === 'workspace'">
        <p class="ai-muted">选择新会话的归属与历史会话范围。</p>
        <button class="pick-row" @click="chooseWorkspace(null)">
          <I name="folder" />未分组<I name="check" v-if="!workspace" />
        </button>
        <button v-for="s in spaces.data.value" class="pick-row" @click="chooseWorkspace(s.id)">
          <I name="folder" />{{ s.name }}<I name="check" v-if="same(s.id, workspace)" />
        </button>
        <button v-if="spaces.error.value" class="text-link" @click="spaces.refresh()">重新获取工作区</button>
      </template>
      <template v-if="panel === 'mode'">
        <button class="pick-row" v-for="(name, k) in scenes" :key="k" @click="enterMode(k)">
          <I
            :name="k === 'DEPLOY' ? 'shield-alert' : 'shield-check'"
            :class="k === 'DEPLOY' ? 'amber' : 'blue'"
          />
          <span class="grow"
            ><b>{{ name }}</b
            ><small class="block">{{
              k === 'DEPLOY' ? '可按账号授权与审批策略执行变更' : '查看运行状态、收集证据和定位故障'
            }}</small></span
          ><I name="check" v-if="k === scene" />
        </button>
      </template>

      <template v-if="panel === 'expert'">
        <p class="ai-muted">选择专家会启用专家团协作。切换单人或专家团模式需要新会话。</p>
        <button v-if="!sid" class="pick-row" @click="pickExpert()">
          <I name="sparkles" />单智能体<I v-if="!expertName" name="check" :n="16" />
        </button>
        <button class="pick-row" @click="pickExpert(undefined, true)">
          <I name="users-round" />专家团 · 自动匹配<I v-if="expertName === '专家团'" name="check" :n="16" />
        </button>
        <button
          class="pick-row"
          v-for="r in visibleExperts"
          :key="r.key"
          :disabled="!!sid && r.taskMode === 'DEPLOY' && !deployed"
          @click="pickExpert(r)"
        >
          <ExpertBadge
            :name="r.key"
            :size="33"
            :color="/^#[0-9a-f]{6}$/i.test(r.color) ? r.color : '#3071e9'"
          />
          <span class="grow"
            ><b>{{ r.name }}</b
            ><small class="block">{{ r.description }}</small></span
          ><span class="micro">{{ r.taskMode === 'DEPLOY' ? '部署' : '诊断' }}</span
          ><I v-if="expert?.key === r.key" name="check" :n="16" />
        </button>
        <button v-if="experts.error.value" class="text-link" @click="experts.refresh()">
          重新加载专家列表
        </button>
        <button v-if="sid" class="btn soft full" @click="newSession">新建会话选择专家</button>
      </template>
      <template v-if="panel === 'model' || panel === 'thinking'">
        <template v-if="panel === 'model'">
          <div class="section-heading">
            <h3>会话模型</h3>
            <button class="text-link" @click="config.refresh()">刷新配置</button>
          </div>
          <div class="pick-row active">
            <I name="layers" /><b class="grow">{{ model || '未配置' }}</b
            ><small>{{ cfg?.provider }}</small>
          </div>
          <p v-if="modelIssue || config.error.value" class="ai-muted">
            {{ modelIssue || config.error.value }}
          </p>
          <ModelConnection v-if="cfg" :config="cfg" :disabled="busy || running || config.loading.value"
            @updated="applyModelConfig" />
        </template>
        <h3>本机思考强度</h3>
        <div class="segmented">
          <button
            v-for="(v, i) in THINK_OPTIONS"
            :key="v.value"
            :aria-pressed="level === i"
            @click="level = i"
          >
            {{ v.label }}
          </button>
        </div>
        <h3>对话显示</h3>
        <div class="segmented">
          <button
            v-for="(name, key) in formats"
            :key="key"
            :aria-pressed="focusMode === key"
            @click="focusMode = key"
          >
            {{ name }}
          </button>
        </div>
        <p class="ai-muted">精简隐藏执行步骤，标准折叠工具输出，详细展开命令与证据。</p>
        <button class="btn primary full" @click="hide">完成</button>
      </template>
      <template v-if="panel === 'search'">
        <div class="pick-row">
          <I name="globe" /><b class="grow">智能搜索</b>{{ searching ? '已开启' : '未开启' }}
        </div>
        <p class="ai-muted">
          {{
            !cfg?.webSearchSupported
              ? '请在模型设置中检查个人搜索密钥和平台权限。'
              : !canSearch
                ? '当前目标未开放智能搜索。'
                : '开启后，平台可按需调用搜索服务。设置将同步到当前账号。'
          }}
        </p>
        <button class="btn full" @click="savePreference()" v-if="canSearch" :disabled="busy || running">
          {{ searching ? '关闭智能搜索' : '开启智能搜索' }}
        </button>
        <button class="text-link" v-else @click="config.refresh()">刷新配置</button>
      </template>
      <template v-if="panel === 'files'">
        <button class="btn primary full" @click="pickFromDevice" :disabled="files.length >= 4 || !!progress">
          <I name="cloud-upload" />从设备添加
        </button>
        <p class="ai-muted">支持日志、配置、文档和图片，每条消息最多 4 个附件。</p>
        <div class="section-heading">
          <h3>个人附件库</h3>
          <button class="text-link" @click="library.refresh()">刷新</button>
        </div>
        <button
          v-for="f in library.data.value?.items"
          :key="f.id"
          class="pick-row"
          :disabled="f.bound || f.parseStatus !== 'OK' || !!progress"
          @click="useAttachment(f)"
        >
          <I name="file-text" /><span class="grow">{{ f.fileName }}</span
          ><small>{{ f.bound ? '已关联' : attachmentStatus(f.parseStatus) }}</small>
        </button>
        <p v-if="!library.data.value?.items?.length" class="ai-muted">
          {{ library.loading.value ? '正在读取…' : library.error.value || '暂无可用附件' }}
        </p>
      </template>
      <template v-if="panel === 'tools'">
        <button class="pick-row" v-for="v in tools" @click="jumpToTool(v.i)">
          <I name="square-terminal" /><span class="grow">{{ v.turn.purpose || v.turn.name }}</span
          ><small>{{ !v.turn.done ? '待核对' : v.turn.ok ? '完成' : '异常' }}</small>
        </button>
        <p v-if="!tools.length" class="ai-muted">当前会话尚无执行记录</p>
      </template>
      <ReleaseAssist
        v-if="panel === 'release' && selectedId"
        :host="selectedId"
        @draft="
          (v) => {
            hide()
            draft(v)
          }
        "
      />
      <template v-if="panel === 'more'">
        <button v-if="sid && turns.length" class="pick-row" @click="show('find')">
          <I name="search" />查找会话内容
        </button>
        <button
          v-if="sid && latestReport >= 0"
          class="pick-row"
          @click="exportSession(true)"
        >
          <I name="file-text" />导出摘要
        </button>
        <button v-if="sid && turns.length" class="pick-row" @click="exportSession(false)">
          <I name="cloud-download" />导出记录
        </button>
        <button class="pick-row" v-if="sid" @click="show('context')"><I name="activity" />排查上下文</button>
        <button class="pick-row" v-if="sid" @click="show('tools')"><I name="list-check" />执行记录</button>
        <button class="pick-row" @click="show('files')"><I name="folder-open" />附件库</button>
        <button class="pick-row" @click="show('expert')"><I name="users-round" />专家团</button>
        <button class="pick-row" @click="show('model')"><I name="settings-2" />模型设置</button>
        <button v-if="question.trim() || files.length" class="pick-row" :disabled="locked" @click="discardInput">
          <I name="x" />清空当前草稿
        </button>
        <button class="pick-row" @click="refreshPage"><I name="refresh-cw" />刷新当前页面</button>
        <button class="pick-row" v-if="current && !sid" @click="show('release')">
          <I name="rocket" />AI 编排项目上线
        </button>
        <button class="pick-row" @click="show('help')"><I name="book-open" />操作指引</button>
      </template>
      <template v-if="panel === 'help'">
        <h3>1　确认目标</h3>
        <p>从顶部选择主机或分组。工作区用于整理会话。</p>
        <h3>2　填写问题</h3>
        <p>点击常用任务或输入 / 选择模板。补充时间、影响范围和已排查的步骤，核对后再发送。</p>
        <h3>3　跟踪进展</h3>
        <p>展开执行记录查看命令和输出。仅在核实目标与变更内容后批准操作。离开对话不会自动停止服务端任务。</p>
      </template>
    </AiSheet>
  </div>
</template>
