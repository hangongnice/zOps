<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import I from '../components/I.vue'
import { api, auth, fleet, hosts, useLoad } from '../lib/state'
import { ask } from '../lib/ui'
import { same, statusLabel } from '../lib/rules'
import { routeId } from '../lib/entityId'
import type { HostGroup, HostGroupForm } from '../lib/opsModels'
import { groupBody, sameGroup } from '../lib/ops'
import { useWrite, withLock } from '../lib/write'
const route = useRoute(),
  router = useRouter(),
  creating = route.params.id === 'new',
  id = routeId(route.params.id),
  path = '/host-groups'
const edit = creating || route.query.edit === '1'
const q = ref(''),
  kind = ref(''),
  done = ref(false)
const form = ref<HostGroupForm>({ name: '', description: '', hostIds: [], type: 'GROUP' })
const { data, error, loading, refresh } = useLoad(async () => {
  const groups = await api().get<HostGroup[]>(path)
  const active = groups.find((g) => same(g.id, id))
  if (id && !active) throw Error('分组已不存在或没有访问权限')
  if (active && edit)
    form.value = {
      name: active.name,
      type: active.type,
      description: active.description || '',
      hostIds: active.hostIds.map(String)
    }
  return { groups, active }
}, !creating)
const { busy, run, error: problem, uncertain, commit } = useWrite()
const group = computed(() => data.value?.active)
const matches = (text: string) => text.toLowerCase().includes(q.value.trim().toLowerCase())
const list = computed(
  () =>
    data.value?.groups.filter(
      (g) =>
        (!kind.value || kind.value === g.type) &&
        matches([g.name, g.description, ...g.hosts.map((h) => h.name)].join(' '))
    ) || []
)
const options = computed(() => hosts.value.filter((h) => matches(h.name + ' ' + h.host)))
const hidden = computed(() => form.value.hostIds.filter((v) => !hosts.value.some((h) => same(v, h.id))))
function state(key: unknown) {
  const h = fleet.value?.hosts.find((h) => same(h.hostId, key))
  return h ? statusLabel(h) : '未采样'
}
const dirty = computed(() => {
  if (!edit) return false
  if (creating) return !!(form.value.name || form.value.hostIds.length || form.value.description)
  if (!group.value) return false
  try {
    return JSON.stringify(groupBody(group.value)) !== JSON.stringify(groupBody(form.value))
  } catch {
    return true
  }
})
onBeforeRouteLeave(
  () =>
    !auth.value ||
    !dirty.value ||
    done.value ||
    busy.value ||
    ask('放弃修改？', '未保存的分组信息会丢失。', '放弃', true)
)
function save(remove = false) {
  void run(async () => {
    const c = api(),
      original = group.value
    if (!creating && !original) throw Error('请重新打开分组')
    const body = remove ? null : groupBody(form.value)
    const title = remove ? '删除分组' : creating ? '新建分组' : '保存分组'
    const text = remove
      ? original!.name + '\n仅移除分组关系，主机不会被删除。'
      : body!.name +
        '\n共 ' +
        body!.hostIds.length +
        ' 台主机\n' +
        body!.hostIds.map((h) => hosts.value.find((x) => same(h, x.id))?.name || '#' + h).join('、')
    if (!(await ask(title + '？', text, title, remove))) return
    if (creating) await commit(() => c.post(path, body))
    else if (id && original)
      await withLock('GROUP', id, title, async () => {
        const fresh = (await c.get<HostGroup[]>(path)).find((g) => same(g.id, id))
        if (!sameGroup(original, fresh)) throw Error('分组成员或配置已变化，请返回后重新核对')
        if (remove) await commit(() => c.remove(path + '/' + id))
        else await commit(() => c.put(path + '/' + id, body))
      })
    done.value = true
  }).then(() => {
    if (done.value && auth.value) router.back()
  })
}
</script>
<template>
  <Frame
    :title="edit ? (creating ? '新建资产分组' : '编辑资产分组') : group?.name || '资产分组'"
    :loading="busy || loading"
    :error="error"
    :refresh="!edit ? () => refresh() : undefined"
  >
    <template #right>
      <button v-if="!edit && !id" class="link" @click="router.push('/groups/new')">新建分组</button>
      <button v-if="!edit && group" class="link" @click="router.push('/groups/' + id + '?edit=1')">
        编辑
      </button>
    </template>
    <template v-if="edit && (creating || group)">
      <fieldset :disabled="busy || uncertain" class="stack">
        <div class="card stack">
          <label>分组名称<input v-model="form.name" maxlength="64" placeholder="例如 广州生产环境" /></label>
          <label
            >对象类型<select v-model="form.type">
              <option value="GROUP">主机分组</option>
              <option value="CLUSTER">主机集群</option>
            </select></label
          >
          <label>说明<textarea rows="2" v-model="form.description" /></label>
        </div>
        <div class="card">
          <h3>已选 {{ form.hostIds.length }} 台</h3>
          <p v-if="hidden.length" class="chip warn">本次保留 {{ hidden.length }} 条暂不可见的原成员记录。</p>
          <input type="search" v-model="q" aria-label="查找成员" placeholder="输入主机名或地址" />
          <label class="check" v-for="h in options" :key="h.id"
            ><input type="checkbox" v-model="form.hostIds" :value="String(h.id)" />{{ h.name
            }}<small>{{ h.env }} · {{ h.host }}</small></label
          >
        </div>
      </fieldset>
    </template>
    <template v-else-if="group">
      <div class="card">
        <h3>{{ group.type === 'CLUSTER' ? '主机集群' : '主机分组' }} · {{ group.hosts.length }} 台</h3>
        <p class="sub">{{ group.description || '暂无说明' }}</p>
      </div>
      <div class="head"><h2>成员主机</h2></div>
      <div class="card group">
        <Row
          v-for="h in group.hosts"
          :key="h.id"
          icon="server"
          :title="h.name"
          :sub="h.host + ':' + h.port"
          @click="router.push('/host/' + h.id)"
          ><small>{{ state(h.id) }}</small></Row
        >
        <p v-if="!group.hosts.length" class="empty">暂无可见主机</p>
      </div>
      <details class="card" style="margin-top: 14px">
        <summary class="red">移除分组关系</summary>
        <button class="btn danger full" :disabled="uncertain || busy" @click="save(true)">删除分组</button>
      </details>
      <p class="chip bad" v-if="problem" role="alert">{{ problem }}</p>
    </template>
    <template v-else-if="!id && !edit">
      <label class="search"
        ><I name="search" /><input
          v-model="q"
          type="search"
          placeholder="搜索分组或成员主机"
          aria-label="搜索分组"
      /></label>
      <div class="tabs">
        <button
          class="tab"
          v-for="[k, n] in [
            ['', '全部'],
            ['GROUP', '分组'],
            ['CLUSTER', '集群']
          ]"
          :class="{ on: k === kind }"
          @click="kind = k"
        >
          <span>{{ n }}</span>
        </button>
      </div>
      <div class="card group">
        <Row
          v-for="g in list"
          :key="g.id"
          :title="g.name"
          :sub="g.type === 'CLUSTER' ? '主机集群' : '主机分组'"
          icon="folder-tree"
          @click="router.push('/groups/' + g.id)"
          ><b class="badge">{{ g.hosts.length }} 台</b></Row
        >
        <p v-if="!list.length && !loading && !error" class="empty">没有匹配的分组</p>
      </div>
    </template>
    <template #bottom v-if="edit">
      <div class="stack full">
        <p class="chip bad" v-if="problem" role="alert">{{ problem }}</p>
        <button
          class="btn primary full"
          :disabled="busy || uncertain || !dirty || !!error"
          @click="save(false)"
        >
          保存分组
        </button>
      </div>
    </template>
  </Frame>
</template>
