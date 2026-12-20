<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { terminalTicket } from '@/api/terminal'
import { toErrorText } from '@/api/http'
import { workspacePath } from '@/utils/workspace'
import { terminalTheme } from '@/composables/useTheme'
import { onAuthRevoked } from '@/stores/auth'
import type { DbEngine, HostDbTarget } from '@/api/database'

const props = defineProps<{
  modelValue: boolean
  hostId: number | null
  engine: DbEngine
  serviceName: string
  target?: HostDbTarget | null
  canManage?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
}>()

const router = useRouter()
const visible = computed({
  get: () => props.modelValue,
  set: (v) => {
    if (!v) cleanup()
    emit('update:modelValue', v)
  },
})

const fullscreen = ref(false)
const connecting = ref(false)
const error = ref('')
const hostEl = ref<HTMLElement | null>(null)

let term: Terminal | null = null
let fit: FitAddon | null = null
let ws: WebSocket | null = null
let resizeObs: ResizeObserver | null = null
let generation = 0

function buildCliCommand(engine: DbEngine, t: HostDbTarget | null | undefined): string {
  if (!t) return ''
  const safeName = /^[A-Za-z0-9_.@-]{1,128}$/.test(t.name) ? t.name : ''
  if (t.source === 'docker' && safeName) {
    if (engine === 'mysql') {
      return `docker exec -it ${safeName} sh -c 'MYSQL_PWD="\${MYSQL_ROOT_PASSWORD:-\${MARIADB_ROOT_PASSWORD:-}}" mysql -uroot || mariadb -uroot'`
    }
    if (engine === 'postgres') {
      return `docker exec -it ${safeName} sh -c 'psql -U "\${POSTGRES_USER:-postgres}"'`
    }
    if (engine === 'redis') {
      return `docker exec -it ${safeName} sh -c 'if [ -n "$REDIS_PASSWORD" ]; then redis-cli -a "$REDIS_PASSWORD"; else redis-cli; fi'`
    }
    if (engine === 'mongodb') {
      return `docker exec -it ${safeName} sh -c 'mongosh || mongo'`
    }
  } else {
    if (engine === 'mysql') return 'mysql || mariadb'
    if (engine === 'postgres') return 'su - postgres -c psql'
    if (engine === 'redis') return 'redis-cli'
    if (engine === 'mongodb') return 'mongosh || mongo'
  }
  return ''
}

function cleanup() {
  ++generation
  connecting.value = false
  resizeObs?.disconnect()
  resizeObs = null
  if (ws) {
    ws.onmessage = ws.onerror = ws.onclose = null
    try { ws.close() } catch { /* ignore */ }
    ws = null
  }
  if (term) {
    try { term.dispose() } catch { /* ignore */ }
    term = null
  }
  fit = null
}

async function connect() {
  cleanup()
  error.value = ''
  const { hostId, canManage, engine, target } = props
  const cmd = buildCliCommand(engine, target)
  const version = generation
  const isCurrent = () => version === generation && visible.value
  if (!visible.value) return
  if (!hostId) {
    error.value = '未选择主机'
    return
  }
  if (canManage === false) {
    error.value = '数据库直连终端需要宿主机交互式 Shell，团队共享主机仅限团队管理员使用；日常排查请使用「SQL 只读查询」。'
    return
  }
  connecting.value = true
  try {
    const r = await terminalTicket(hostId)
    if (!isCurrent()) return
    if (r.code !== 0 || !r.data?.ticket) {
      error.value = r.message || '无法获取终端连接凭据（请确认当前账号拥有该主机的写入权限）'
      return
    }
    if (r.data.allowInteractive === false) {
      error.value = '数据库直连终端需要宿主机交互式 Shell，团队共享主机仅限团队管理员使用；日常排查请使用「SQL 只读查询」。'
      return
    }
    await nextTick()
    const element = hostEl.value
    if (!isCurrent() || !element) return
    const terminal = term = new Terminal({
      fontSize: 13,
      lineHeight: 1.25,
      cursorBlink: true,
      scrollback: 5000,
      theme: terminalTheme(),
    })
    const fitAddon = fit = new FitAddon()
    terminal.loadAddon(fitAddon)
    terminal.open(element)
    fitAddon.fit()

    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
    const wsUrl = `${proto}//${location.host}${workspacePath('/ws/terminal')}?ticket=${encodeURIComponent(r.data.ticket)}&mode=interactive&cols=${terminal.cols}&rows=${terminal.rows}`
    const socket = ws = new WebSocket(wsUrl)
    const ownsSocket = () => isCurrent() && ws === socket
    let autoSent = false

    socket.onmessage = (ev) => {
      if (!ownsSocket()) return
      try {
        const msg = JSON.parse(String(ev.data))
        if (msg.type === 'output' && typeof msg.data === 'string') {
          terminal.write(msg.data)
        } else if (msg.type === 'ready') {
          if (cmd && !autoSent && socket.readyState === WebSocket.OPEN) {
            autoSent = true
            socket.send(JSON.stringify({ type: 'input', data: cmd + '\r' }))
          }
          terminal.focus()
        } else if (msg.type === 'error' && msg.message) {
          terminal.writeln(`\r\n\x1b[31m${msg.message}\x1b[0m`)
        }
      } catch {
        terminal.write(String(ev.data))
      }
    }
    socket.onerror = socket.onclose = () => {
      if (!ownsSocket()) return
      cleanup()
      error.value = '终端 WebSocket 连接中断'
    }
    terminal.onData((data) => {
      if (ownsSocket() && socket.readyState === WebSocket.OPEN) {
        socket.send(JSON.stringify({ type: 'input', data }))
      }
    })
    resizeObs = new ResizeObserver(() => {
      if (!ownsSocket()) return
      fitAddon.fit()
      if (socket.readyState === WebSocket.OPEN) {
        socket.send(JSON.stringify({ type: 'resize', cols: terminal.cols, rows: terminal.rows }))
      }
    })
    resizeObs.observe(element)
  } catch (e) {
    if (isCurrent()) {
      cleanup()
      error.value = toErrorText(e, '无法建立数据库终端连接')
    }
  } finally {
    if (isCurrent()) connecting.value = false
  }
}

watch([visible, () => props.hostId, () => props.engine, () => props.serviceName, () => props.canManage,
  () => props.target?.source, () => props.target?.name, () => props.target?.port, () => props.target?.unit,
  () => props.target?.instanceId,
], ([open]) => {
  if (open) void connect()
  else cleanup()
}, { immediate: true })

watch(fullscreen, () => {
  void nextTick(() => fit?.fit())
})

onAuthRevoked(() => { if (visible.value) visible.value = false })
onDeactivated(() => { cleanup(); if (visible.value) visible.value = false })
onBeforeUnmount(cleanup)

function openFullTerminal() {
  visible.value = false
  if (props.hostId) {
    void router.push({ name: 'terminal', query: { host: String(props.hostId) } })
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :width="fullscreen ? '96vw' : 'min(920px, 94vw)'"
    :fullscreen="fullscreen"
    append-to-body
    align-center
    destroy-on-close
  >
    <template #header>
      <div class="db-term-head">
        <strong class="db-term-title">终端 · {{ serviceName || engine }}</strong>
        <div class="db-term-tools">
          <button type="button" class="db-term-act" @click="fullscreen = !fullscreen">
            {{ fullscreen ? '还原窗口' : '全屏' }}
          </button>
          <button type="button" class="db-term-act" @click="openFullTerminal">独立终端页 ↗</button>
        </div>
      </div>
    </template>

    <div v-if="error" class="db-term-err">
      <p>{{ error }}</p>
      <div class="db-term-err-acts">
        <el-button type="primary" @click="connect">重新连接</el-button>
        <el-button @click="openFullTerminal">前往主机终端</el-button>
      </div>
    </div>
    <div v-else v-loading="connecting" ref="hostEl" class="db-term-stage" :class="{ 'is-fullscreen': fullscreen }" />
  </el-dialog>
</template>

<style scoped>
.db-term-head { display: flex; align-items: center; gap: 12px; width: 100%; padding-right: 28px; box-sizing: border-box; }
.db-term-title { font-size: 16px; font-weight: 600; color: var(--text); }
.db-term-act { border: 1px solid var(--border-strong); background: var(--bg-card); color: var(--text-muted); font: inherit; font-size: 12.5px; cursor: pointer; padding: 3px 10px; border-radius: 6px; transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast); }
.db-term-act:hover { border-color: var(--accent-border); background: var(--accent-soft); color: var(--accent); }
.db-term-tools { margin-left: auto; display: flex; align-items: center; gap: 8px; }
.db-term-stage {
  width: 100%;
  height: min(62vh, 560px);
  min-height: 380px;
  border-radius: 8px;
  background: #000;
  padding: 6px;
  box-sizing: border-box;
  overflow: hidden;
}
.db-term-stage.is-fullscreen {
  height: calc(100vh - 110px);
}
.db-term-err {
  padding: 28px 20px;
  border-radius: 6px;
  border: 1px solid var(--card-border);
  background: var(--bg-subtle);
  text-align: center;
}
.db-term-err p { margin: 0 0 14px; color: var(--text-muted); }
.db-term-err-acts { display: flex; justify-content: center; gap: 10px; }
</style>
