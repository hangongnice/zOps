<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import Frame from '../components/Frame.vue'
import { useListState } from '../lib/listState'
import I from '../components/I.vue'
import Row from '../components/Row.vue'
import { api, auth, hostName, useLoad, tell } from '../lib/state'
import { beforePageChange, useWrite, withLock } from '../lib/write'
import { contentFingerprint } from '../lib/contentFingerprint'
import { newRequestId } from '../lib/requestId'
import { childPath } from '../lib/ops'
import { ask } from '../lib/ui'
import type { RemoteEntry } from '../lib/models'
const route = useRoute(),
  router = useRouter(),
  id = String(route.params.id)
const path = String(route.query.path || '/'),
  view = route.query.read === '1'
interface TrashEntry {
  token: string
  name: string
  origin: string
  deletedAt: number
  size: number
}
const trash = route.query.trash === '1',
  opened = ref(''),
  changeName = ref(''),
  mkdir = ref(false)
const base = '/ops/files',
  trashPath = base + '/trash?hostId=' + id
const { data, error, refresh, loading } = useLoad(async () => {
  opened.value = ''
  mkdir.value = false
  changeName.value = ''
  if (trash) return { trash: await api().get<TrashEntry[]>(trashPath, 120000) }
  const endpoint =
    '/ops/files/' + (view ? 'preview' : 'list') + '?hostId=' + id + '&path=' + encodeURIComponent(path)
  if (view)
    return {
      file: await api().get<{ binary: boolean; bytes: number; truncated?: boolean; text: string }>(
        endpoint,
        60000
      )
    }
  return { entries: await api().get<RemoteEntry[]>(endpoint, 120000) }
})
const { query, limit } = useListState({ query: '', limit: 50 })
const matches = computed(() => {
  const q = query.value.trim().toLowerCase()
  const entries = data.value?.entries ?? []
  return q ? entries.filter(f => f.name.toLowerCase().includes(q)) : entries
})
watch(query, () => { limit.value = 50 })
function open(f: RemoteEntry) {
  if (!f.name || ['.', '..'].includes(f.name) || /[\/\0]/.test(f.name)) return
  router.push({
    path: route.path,
    query: {
      path: path.replace(/\/$/, '') + '/' + f.name,
      read: f.dir ? undefined : '1',
      restricted: f.restricted || route.query.restricted ? '1' : undefined
    }
  })
}
function size(n: number) {
  return !Number.isFinite(n)
    ? '—'
    : n < 1024
      ? n + ' B'
      : n < 1048576
        ? (n / 1024).toFixed(1) + ' KB'
        : (n / 1048576).toFixed(1) + ' MB'
}
const input = ref<HTMLInputElement>()
const { busy, run, error: issue, uncertain, commit } = useWrite()
const dirty = computed(() => !uncertain.value && changeName.value !== opened.value)
function allowDiscard() {
  return !dirty.value || ask('放弃修改？', mkdir.value ? '输入的目录名称将丢失。' : '输入的新名称将丢失。', '放弃', true)
}
beforePageChange(() => !auth.value || busy.value || allowDiscard())
async function reload() {
  if (busy.value || !(await allowDiscard())) return
  if (!uncertain.value) issue.value = ''
  await refresh()
}
const progress = ref(''),
  cancelled = ref(false),
  canCancel = ref(false),
  stage = ref('')
const restricted = route.query.restricted === '1'
let controller: AbortController | undefined
function cancel() {
  cancelled.value = true
  canCancel.value = false
  progress.value = '正在取消…'
  controller?.abort()
}
function check() {
  if (cancelled.value) throw Error('传输已取消')
}
async function upload() {
  const file = input.value?.files?.[0]
  if (input.value) input.value.value = ''
  if (!file || view || restricted || trash || dirty.value || uncertain.value || !data.value?.entries) return
  await run(async () => {
    stage.value = ''
    if (!file.size || file.size > 10 * 1024 ** 3) throw Error('请选择非空且不超过 10 GB 的文件')
    const dest = childPath(path, file.name)
    const dir = path.replace(/\/$/, '') + '/'
    if (data.value?.entries?.some((x) => x.name === file.name))
      throw Error('目录下已有同名文件，请先重命名。')
    if (
      !(await ask(
        '上传文件？',
        hostName(id) + '\n' + dest + '\n' + size(file.size) + ' · 不覆盖已有文件。',
        '开始上传'
      ))
    )
      return
    const c = api(),
      temp = dir + '.zops-' + newRequestId() + '.part'
    let uploadId = '',
      started = false
    cancelled.value = false
    canCancel.value = true
    controller = new AbortController()
    try {
      progress.value = '正在核对文件摘要…'
      const hash = await contentFingerprint(file, controller.signal)
      check()
      const result = await c.post<{ uploadId: string; totalChunks: number; chunkSize: number }>(
        '/upload/init',
        {
          fileName: file.name,
          fileSize: file.size,
          purpose: 'FILE_TRANSFER',
          targetHostId: id,
          remotePath: temp,
          contentHash: hash
        }
      )
      if (!/^[a-f0-9-]{36}$/i.test(result.uploadId)) throw Error('服务端未返回有效的上传标识')
      uploadId = result.uploadId
      const { chunkSize, totalChunks } = result
      if (
        !Number.isSafeInteger(chunkSize) ||
        chunkSize < 1 ||
        totalChunks !== Math.ceil(file.size / chunkSize)
      )
        throw Error('服务端分片参数错误')
      for (let i = 0; i < totalChunks; i++) {
        check()
        progress.value =
          '上传中 · ' + (i + 1) + ' / ' + totalChunks + ' 片 · ' + Math.floor((i / totalChunks) * 100) + '%'
        await c.chunk(uploadId, i, file.slice(i * chunkSize, (i + 1) * chunkSize))
      }
      check()
      progress.value = '复核目标目录…'
      await withLock('HOST', id, '提交文件上传', async () => {
        const entries = await c.get<RemoteEntry[]>(
          '/ops/files/list?hostId=' + id + '&path=' + encodeURIComponent(path),
          120000
        )
        check()
        if (entries.some((x) => x.name === file.name)) throw Error('已有同名文件，已停止上传。')
        canCancel.value = false
        progress.value = '正在写入目标主机…'
        started = true
        stage.value = temp
        await commit(async () => {
          const receipt = await c.post<{ path: string }>('/upload/' + uploadId + '/complete', {}, 120000)
          if (receipt?.path !== temp) throw Error('文件回执不匹配')
        })
        const params = new URLSearchParams({
          hostId: id,
          from: temp,
          to: dest,
          copy: 'false',
          overwrite: 'false'
        })
        await commit(async () => {
          const moved = await c.post<{ path: string }>('/ops/files/move?' + params, {}, 120000)
          if (moved?.path !== dest) throw Error('未能核实最终路径')
        })
        stage.value = ''
      })
      tell('上传完成 · ' + file.name)
      await refresh()
    } finally {
      progress.value = ''
      canCancel.value = false
      controller = undefined
      if (uploadId && !started && c.active)
        try {
          await c.remove('/upload/' + uploadId)
        } catch {
          tell('未能清理服务器缓存分片，请稍后核对')
        }
    }
  })
}
function download() {
  if (!view || restricted) return
  void run(async () => {
    if (!(await ask('下载到本机？', hostName(id) + '\n' + path, '准备下载'))) return
    const c = api()
    cancelled.value = false
    canCancel.value = true
    progress.value = '准备下载…'
    try {
      type Status = { status: string; size: number; error?: string }
      const start = await c.post<Status & { downloadId: string }>(
        '/ops/files/download/prepare?hostId=' + id + '&path=' + encodeURIComponent(path)
      )
      if (!/^[a-f0-9-]{36}$/i.test(start.downloadId)) throw Error('无效的下载标识')
      let state: Status = start
      while (state.status === 'PREPARING') {
        check()
        await new Promise((r) => setTimeout(r, 1500))
        check()
        state = await c.get<Status>('/ops/files/download/' + start.downloadId + '/status')
      }
      check()
      if (state.status !== 'READY') throw Error(state.error || '文件尚未准备好')
      canCancel.value = false
      progress.value = '正在保存 · ' + size(state.size)
      await c.download(start.downloadId, state.size, path.split('/').at(-1)!)
      tell('文件已交给系统保存')
    } finally {
      canCancel.value = false
      progress.value = ''
    }
  })
}
async function toggle(entry?: RemoteEntry) {
  if (busy.value || uncertain.value || !(await allowDiscard())) return
  issue.value = ''
  mkdir.value = entry ? false : !mkdir.value
  opened.value = entry && entry.name !== opened.value ? entry.name : ''
  changeName.value = opened.value
}
function change(action: 'mkdir' | 'rename' | 'trash', entry?: RemoteEntry) {
  void run(async () => {
    if (restricted || view || trash || entry?.restricted || uncertain.value) return
    const c = api(),
      label = { mkdir: '新建目录', rename: '重命名', trash: '移入回收站' }[action]
    const from = entry ? childPath(path, entry.name) : '',
      to = action === 'trash' ? '' : childPath(path, changeName.value)
    if (from === to) throw Error('新名称与原名称相同')
    if (to && data.value?.entries?.some((x) => x.name === changeName.value)) throw Error('已有同名文件或目录')
    const note =
      action === 'trash'
        ? entry?.dir
          ? '该目录及其内容将移到主机回收站。'
          : '文件将移到主机回收站。'
        : '不能覆盖同名项目。'
    if (
      !(await ask(
        label + '？',
        hostName(id) + ' · #' + id + '\n' + [from, to].filter(Boolean).join('\n→ ') + '\n' + note,
        label,
        action === 'trash'
      ))
    )
      return
    await withLock('HOST', id, label, async () => {
      const current = await c.get<RemoteEntry[]>(
        base + '/list?' + new URLSearchParams({ hostId: id, path }),
        120000
      )
      if (entry) {
        const v = current.find((x) => x.name === entry.name)
        if (!v || v.dir !== entry.dir || v.restricted || v.size !== entry.size || v.mtime !== entry.mtime)
          throw Error('原文件或目录已变化，请刷新后重新核对')
      }
      if (to && current.some((v) => v.name === changeName.value)) throw Error('目标已存在，已停止提交')
      if (action === 'trash') {
        await commit(async () => {
          const r = await c.remove<{ trashed: boolean; path: string }>(
            base + '?' + new URLSearchParams({ hostId: id, path: from, permanent: 'false' }),
            undefined,
            120000
          )
          if (!r?.trashed || r.path !== from) throw Error('回收结果待核对')
        })
      } else {
        const params =
          action === 'rename'
            ? new URLSearchParams({ hostId: id, from, to })
            : new URLSearchParams({ hostId: id, path: to })
        await commit(async () => {
          const r = await c.post<{ path: string }>(base + '/' + action + '?' + params, {}, 60000)
          if (r?.path !== to) throw Error('操作回执不匹配')
        })
      }
    })
    await refresh()
    tell(label + '已完成')
  })
}
function restore(v: TrashEntry) {
  void run(async () => {
    if (
      !v.origin ||
      !v.token ||
      !(await ask(
        '还原到原路径？',
        hostName(id) + ' · #' + id + '\n' + v.origin + '\n如果原路径已有文件，将停止还原。',
        '还原'
      ))
    )
      return
    await withLock('HOST', id, '还原文件', async () => {
      const list = await api().get<TrashEntry[]>(trashPath, 120000)
      if (!list.some((t) => t.token === v.token && t.origin === v.origin && t.deletedAt === v.deletedAt))
        throw Error('回收站记录已变化，请刷新')
      await commit(async () => {
        const r = await api().post<{ restored: string }>(
          base + '/trash/restore?' + new URLSearchParams({ hostId: id, token: v.token }),
          {},
          120000
        )
        if (r?.restored !== v.origin) throw Error('还原状态待核对')
      })
    })
    await refresh()
    tell('已还原至 ' + v.origin)
  })
}
</script>
<template>
  <Frame
    :title="trash ? '回收站' : view ? '文本预览' : '文件浏览'"
    :loading="loading || busy"
    :error="issue || error"
    :refresh="reload"
  >
    <template #right>
      <input ref="input" type="file" hidden @change="upload" />
      <button
        v-if="!view && !restricted && !trash"
        class="link"
        :disabled="!data?.entries || busy || uncertain || dirty"
        @click="input?.click()"
      >
        上传文件
      </button>
      <button v-if="view && !restricted" class="link" :disabled="busy" @click="download">下载</button>
    </template>
    <div class="file-context">
      <span class="iconbox"><I name="server" :n="18" /></span>
      <strong class="grow">{{ hostName(id) }}</strong>
      <span class="badge" :class="{amber: restricted}">{{ restricted ? '受保护目录' : view ? '仅预览' : trash ? '回收站' : '文件管理' }}</span>
    </div>
    <div v-if="progress" class="chip" role="status">
      <span class="grow">{{ progress }}</span
      ><button class="link" v-if="canCancel" @click="cancel">取消传输</button>
    </div>
    <p v-if="stage && !busy" class="chip warn">目标提交未确认，请检查临时文件 {{ stage }}。不要直接重传。</p>
    <section class="ops-list" v-if="trash">
      <p class="ops-note">还原至原路径，遇到同名文件时停止。永久清理请使用网页版。</p>
      <article class="card" v-for="t in data?.trash" :key="t.token">
        <b>{{ t.name }}</b>
        <p class="mono">{{ t.origin || '原路径未知' }}</p>
        <div class="between">
          <small
            >{{ t.deletedAt ? new Date(t.deletedAt * 1000).toLocaleString() : '时间未知' }} ·
            {{ size(t.size) }}</small
          >
          <button class="link" @click="restore(t)" :disabled="busy || uncertain || !t.origin">还原</button>
        </div>
      </article>
      <p class="empty" v-if="!loading && !error && !data?.trash?.length">回收站为空</p>
    </section>
    <div v-else class="head file-path">
      <I :name="view ? 'file-text' : 'folder-open'" :n="17" />
      <b class="mono">{{ path === '/' ? '根目录 /' : path }}</b
      ><button v-if="path !== '/'" class="link" :disabled="busy" @click="router.back()">上一级</button>
    </div>
    <div v-if="data?.entries?.length" class="search file-search">
      <I name="search" :n="17" />
      <input v-model="query" type="search" aria-label="搜索当前目录" placeholder="搜索当前目录"
        :disabled="busy || !!opened || mkdir" autocapitalize="off" />
      <small>{{ matches.length }} 项</small>
    </div>
    <div class="actions file-actions" v-if="data?.entries">
      <button class="link" v-if="!restricted" :disabled="busy || uncertain" @click="toggle()">
        <I :name="mkdir ? 'x' : 'plus'" :n="16" />{{ mkdir ? '取消新建' : '新建目录' }}
      </button>
      <button class="link" :disabled="busy" @click="router.push({ path: route.path, query: { trash: '1' } })">
        <I name="trash-2" :n="16" />回收站
      </button>
    </div>
    <form v-if="mkdir" class="card stack" @submit.prevent="change('mkdir')">
      <label>目录名称<input v-model="changeName" autocapitalize="off" :spellcheck="false" enterkeyhint="done" :disabled="busy || uncertain" /></label>
      <button class="btn primary" :disabled="!changeName || busy || uncertain">确认新建</button>
    </form>
    <div v-if="data?.entries" class="card group">
      <p v-if="!data.entries.length" class="empty">空目录</p>
      <div v-else-if="!matches.length" class="empty">
        没有匹配的文件或目录
        <button class="link full" @click="query = ''">清空搜索</button>
      </div>
      <section v-for="f in matches.slice(0, limit)" :key="f.name" class="file-entry">
        <div class="flex">
          <Row
            class="grow"
            :title="f.name"
            :icon="f.dir ? 'folder' : 'file-text'"
            :sub="f.perms"
            :disabled="busy || (f.restricted && !f.dir)"
            @click="open(f)"
          >
            <small>{{ f.restricted ? '受保护' : f.dir ? '目录' : size(f.size) }}</small>
          </Row>
          <button
            class="back"
            v-if="!restricted && !f.restricted"
            :aria-label="'管理 ' + f.name"
            :disabled="busy || uncertain"
            :aria-expanded="opened === f.name"
            @click="toggle(f)"
          >
            <I name="circle-ellipsis" />
          </button>
        </div>
        <form v-if="opened === f.name" class="stack rename-form" @submit.prevent="change('rename', f)">
          <label
            >新名称<input v-model="changeName" autocapitalize="off" :spellcheck="false" enterkeyhint="done" :disabled="busy || uncertain"
          /></label>
          <div class="actions">
            <button v-if="dirty" type="button" class="btn" :disabled="busy" @click="toggle(f)">取消重命名</button>
            <button v-else type="button" class="btn red" :disabled="busy || uncertain" @click="change('trash', f)">
              移入回收站
            </button>
            <button
              :class="['btn', dirty ? 'primary' : 'soft']"
              :disabled="busy || uncertain || changeName === f.name || !changeName"
            >
              重命名
            </button>
          </div>
        </form>
      </section>
    </div>
    <button v-if="matches.length > limit" class="link full" @click="limit += 50">
      加载更多文件（已显示 {{ limit }} / {{ matches.length }}）
    </button>
    <template v-if="data?.file"
      ><p class="sub">{{ size(data.file.bytes) }} {{ data.file.truncated ? '· 仅显示部分内容' : '' }}</p>
      <p v-if="data.file.binary" class="empty">二进制文件无法直接预览。</p>
      <pre class="log" v-else>{{ data.file.text || '空文件' }}</pre>
    </template>
  </Frame>
</template>
<style scoped>
.file-context {
  display: flex; align-items: center; gap: 10px; padding: 12px;
  background: var(--paper); border: 1px solid var(--line); border-radius: 15px;
}
.file-path { margin-top: 0; }
.file-path svg { color: var(--muted); }
.file-search small { flex: none; font-variant-numeric: tabular-nums; }
.file-search input { margin: 0; }
.file-entry { padding: 8px 0; }
.file-entry .grow { overflow-wrap: anywhere; }
.rename-form { margin: 8px 0 4px; padding: 12px; background: var(--bg); border-radius: 12px; }
.rename-form input { background: var(--paper); }
.head .mono { flex: 1; min-width: 0; }
.head button { flex: none; }
.file-entry + .file-entry {
  border-top: 1px solid var(--line);
}
</style>
