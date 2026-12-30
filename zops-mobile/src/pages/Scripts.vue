<script setup lang="ts">
import { ref, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { routeId } from '../lib/entityId'
import type { ScriptItem, ScriptRunResult } from '../lib/opsModels'
import { api, auth, hostName, hosts, teams, useLoad } from '../lib/state'
import { same, when } from '../lib/rules'
import { ask } from '../lib/ui'
import { beforePageChange, useWrite, withLock } from '../lib/write'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import Row from '../components/Row.vue'
const route = useRoute(),
  router = useRouter(),
  id = routeId(route.params.id)
const creating = route.params.id === 'new',
  editing = creating || route.query.edit === '1'
const q = ref(''),
  scope = ref('全部'),
  done = ref(false)
const target = ref(String(routeId(route.query.host) || '')),
  out = ref<ScriptRunResult & { host: string }>()
const { run, error: problem, busy, commit, uncertain } = useWrite()
const form = ref({ name: '', groupName: '', script: '', description: '' })
const initial = ref(JSON.stringify(form.value))
const { data, error, loading, refresh } = useLoad(async () => {
  if (!id) return { list: await api().get<ScriptItem[]>('/scripts', 30000) }
  const item = await api().get<ScriptItem>('/scripts/' + id)
  if (!same(item.id, id)) throw Error('脚本标识不匹配')
  if (editing && (!item.canEdit || item.isSystem)) throw Error('当前账号无权编辑此脚本')
  form.value = {
    name: item.name,
    groupName: item.groupName || '',
    script: item.script,
    description: item.description || ''
  }
  initial.value = JSON.stringify(form.value)
  return { item }
}, !creating)
const item = computed(() => data.value?.item)
const origin = (s: ScriptItem) => (s.isSystem ? '内置' : s.teamId ? '团队' : '个人')
const scripts = computed(
  () =>
    data.value?.list?.filter(
      (s) =>
        (scope.value === '全部' || origin(s) === scope.value) &&
        [s.name, s.groupName, s.description].join(' ').toLowerCase().includes(q.value.trim().toLowerCase())
    ) || []
)
const dirty = computed(() => JSON.stringify(form.value) !== initial.value)
const selected = computed(() => hosts.value.find((h) => same(h.id, target.value)))
beforePageChange(
  () =>
    !auth.value ||
    !editing ||
    done.value ||
    !dirty.value ||
    busy.value ||
    ask('放弃脚本修改？', '未保存的内容会丢失。', '放弃', true)
)
function action(kind: 'save' | 'delete' | 'clone' | 'run') {
  let destination = ''
  void run(async () => {
    const c = api(),
      old = item.value,
      h = selected.value
    if (kind !== 'save' && !old) return
    if (((kind === 'save' && !creating) || kind === 'delete') && (!old?.canEdit || old.isSystem))
      throw Error('脚本不可修改')
    const body = { ...form.value, name: form.value.name.trim(), groupName: form.value.groupName.trim() }
    if (kind === 'save' && (!body.name || !body.script.trim())) throw Error('名称和脚本内容不能为空')
    if (kind === 'run' && !h) throw Error('请选择目标主机')
    const label = { run: '运行只读脚本', delete: '删除脚本', clone: '复制到个人库', save: '保存脚本' }[kind]
    const detail =
      kind === 'run'
        ? h!.name + ' · ' + (h!.env || '未标环境') + ' · #' + h!.id + '\n' + old!.name + '\n\n' + old!.script
        : body.name +
          '\n' +
          (kind === 'delete'
            ? '删除后无法恢复。'
            : kind === 'clone'
              ? '复制不会执行脚本。'
              : old?.teamId
                ? '保存后同一团队成员将看到新内容。'
                : '仅保存内容，不会自动运行。')
    if (!(await ask(label + '？', detail, label, kind === 'delete'))) return
    const path = '/scripts/' + id
    async function fresh() {
      if (!old) return
      const v = await c.get<ScriptItem>(path)
      if (
        !same(v.id, old.id) ||
        v.updatedAt !== old.updatedAt ||
        v.script !== old.script ||
        v.name !== old.name ||
        v.teamId !== old.teamId ||
        v.canEdit !== old.canEdit
      )
        throw Error('脚本或权限已变化，请返回后重新核对')
    }
    if (kind === 'run' && h) {
      out.value = undefined
      const result = await withLock('HOST', h.id, label, async () => {
        await fresh()
        return commit(async () => {
          const receipt = await c.post<ScriptRunResult>('/hosts/' + h.id + '/scripts/' + id + '/run', {}, 60000)
          if (!receipt) throw Error('脚本执行回执缺失')
          return receipt
        })
      })
      out.value = { ...result, host: h.name }
      if (result.exitCode == null || result.exitCode === -1) uncertain.value = true
      return
    }
    await fresh()
    if (kind === 'clone') {
      await commit(async () => {
        const copy = await c.post<ScriptItem>(path + '/clone')
        if (!routeId(copy?.id)) throw Error('复制结果待核对')
        destination = '/scripts/' + copy.id
      })
    } else if (kind === 'delete') await commit(() => c.remove(path))
    else if (creating) await commit(() => c.post('/scripts', { ...body, visibility: 'PRIVATE' }))
    else await commit(() => c.put(path, body))
    done.value = true
  }).then(() => {
    if (done.value && auth.value) {
      if (destination) router.replace(destination)
      else router.back()
    }
  })
}
</script>
<template>
  <Frame
    :title="creating ? '新建个人脚本' : editing ? '编辑脚本' : id ? '脚本详情' : '脚本库'"
    :refresh="editing ? undefined : () => refresh()"
    :error="error"
    :loading="busy || loading"
  >
    <template #right>
      <button class="link" v-if="!id && !creating" @click="router.push('/scripts/new')">新建脚本</button>
      <button
        class="link"
        v-else-if="item?.canEdit && !item.isSystem && !editing"
        @click="router.push('/scripts/' + id + '?edit=1')"
      >
        编辑
      </button>
    </template>
    <template v-if="!id && !creating">
      <label class="search"
        ><I name="search" /><input
          v-model="q"
          type="search"
          placeholder="搜索名称、说明或分组"
          aria-label="搜索脚本"
      /></label>
      <div class="tabs state-switch">
        <button
          class="tab"
          v-for="k in ['全部', '个人', '团队', '内置']"
          :class="{ on: k === scope }"
          @click="scope = k"
        >
          <span>{{ k }}</span>
        </button>
      </div>
      <div class="card group">
        <Row
          v-for="s in scripts"
          :key="s.id"
          icon="file-code"
          :title="s.name"
          :sub="s.groupName || s.description || s.createdBy || '未分组'"
          @click="router.push({ path: '/scripts/' + s.id, query: { host: target || undefined } })"
          ><span class="badge">{{ origin(s) }}</span></Row
        >
        <p v-if="!loading && !scripts.length" class="empty">没有匹配的脚本</p>
      </div>
    </template>
    <fieldset v-if="editing && (creating || item)" class="card stack" :disabled="busy || uncertain">
      <label>脚本名称<input v-model="form.name" maxlength="100" /></label>
      <label>脚本分组<input v-model="form.groupName" maxlength="64" /></label>
      <label>说明<textarea rows="2" v-model="form.description" maxlength="255" /></label>
      <label
        >脚本内容<textarea
          class="mono"
          rows="9"
          v-model="form.script"
          maxlength="65536"
          autocomplete="off"
          autocapitalize="off"
          spellcheck="false"
        />
      </label>
      <small>{{ item?.teamId ? '保留原团队可见范围' : '保存至个人库' }} · 运行前由平台校验只读权限。</small>
    </fieldset>
    <div v-else-if="item && !editing" class="stack">
      <div class="card">
        <div class="between">
          <h2>{{ item.name }}</h2>
          <span class="badge">{{ origin(item) }}</span>
        </div>
        <small
          >{{ item.groupName || '未分组' }} ·
          {{
            item.teamId
              ? teams.find((t) => same(t.id, item?.teamId))?.name || '团队 #' + item.teamId
              : item.createdBy || '平台'
          }}</small
        >
        <p>{{ item.description }}</p>
        <pre class="trace">{{ item.script }}</pre>
        <button class="link" :disabled="busy || uncertain" @click="action('clone')">复制到个人库</button>
      </div>
      <div class="card">
        <label
          >目标主机<select v-model="target" :disabled="busy || uncertain" @change="out = undefined">
            <option value="">请选择主机</option>
            <option v-for="h in hosts" :value="String(h.id)">{{ h.name }} · {{ h.env || '#' + h.id }}</option>
          </select></label
        >
        <p class="chip script-notice">仅运行平台允许的只读脚本，操作将记入审计。</p>
      </div>
      <div v-if="out" class="card script-result">
        <div class="sub muted">执行结果</div>
        <div class="between">
          <h3>{{ out.host }}</h3>
          <span class="badge" :class="uncertain ? 'amber' : out.success ? 'green' : 'red'">{{
            uncertain ? '结果待核对' : out.success ? '执行成功' : '执行失败'
          }}</span>
        </div>
        <small>{{ when(out.runAt) }} · {{ out.durationMs }} ms · 退出码 {{ out.exitCode ?? '—' }}</small>
        <pre class="trace">{{
          [out.stdout, out.stderr, out.error].filter(Boolean).join('\n') || '无输出'
        }}</pre>
      </div>
      <details v-if="item.canEdit && !item.isSystem" class="card">
        <summary class="red">删除脚本</summary>
        <button class="btn danger full" :disabled="busy || uncertain" @click="action('delete')">
          删除此脚本
        </button>
      </details>
    </div>
    <template #bottom v-if="item || creating">
      <div class="stack full">
        <p v-if="problem" class="chip bad" role="alert">{{ problem }}</p>
        <button
          v-if="editing"
          class="btn primary full"
          :disabled="busy || uncertain || !dirty"
          @click="action('save')"
        >
          保存脚本
        </button>
        <div v-else class="actions">
          <button class="btn" :disabled="!selected || busy" @click="router.push('/records?host=' + target)">
            操作审计
          </button>
          <button
            class="btn primary wide"
            :disabled="!selected || uncertain || busy || !item?.script.trim()"
            @click="action('run')"
          >
            核对并运行
          </button>
        </div>
      </div>
    </template>
  </Frame>
</template>
