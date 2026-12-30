<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, auth, teams, tell, sync, useLoad } from '../lib/state'
import { ask } from '../lib/ui'
import { same } from '../lib/rules'
import { hostBody, draft, checkHost } from '../lib/changes'
import type { Host } from '../lib/models'
import { beforePageChange, useWrite, withLock } from '../lib/write'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
const router = useRouter(),
  id = String(useRoute().params.id || ''),
  path = '/hosts/' + id
const f = ref(draft()),
  done = ref(false),
  feedback = ref('')
const {
  data: original,
  error: loadError,
  loading
} = useLoad(async () => {
  const h = await api().get<Host>(path)
  if (!same(h.id, id) || !h.canManage) throw Error('没有管理此主机的权限')
  f.value = draft(h)
  return h
}, !!id)
const { busy, error, run, commit, uncertain } = useWrite()
const identity = computed(() => f.value.username + '@' + f.value.host + ':' + f.value.port)
watch([identity, () => f.value.authType], () => {
  f.value.password = ''
  f.value.privateKey = ''
  f.value.passphrase = ''
  f.value.clearPassphrase = false
  feedback.value = ''
})
const dirty = computed(() => JSON.stringify(draft(original.value)) !== JSON.stringify(f.value))
beforePageChange(
  () =>
    !auth.value ||
    done.value ||
    !dirty.value ||
    busy.value ||
    ask('放弃本次编辑？', '未保存的修改会丢失。', '放弃', true)
)
function save(remove = false) {
  let success = ''
  let saved: Host | undefined
  void run(async () => {
    const c = api(),
      h = original.value
    if (id && !h) return
    const body = remove ? null : hostBody(f.value, h)
    const team = teams.value.find((t) => same(t.id, f.value.teamId))
    const line =
      f.value.name +
      ' · ' +
      identity.value +
      '\n归属：' +
      (team?.name || (f.value.teamId ? '团队 #' + f.value.teamId : '个人')) +
      '\n环境：' +
      (f.value.env || '未设置')
    const reason = remove
      ? '将移除平台中的主机登记及相关记录，此操作不可撤销。'
      : h
        ? '保存后将同步网页版。变更地址、端口或用户名会重置已核验的身份。'
        : '确认登记这台主机并保存连接凭据。'
    if (
      !(await ask(
        remove ? '删除主机？' : h ? '保存主机修改？' : '新建主机？',
        line + '\n' + reason,
        remove ? '删除主机' : '确认保存',
        remove || !!h
      ))
    )
      return
    if (h)
      await withLock('HOST', id, remove ? '删除主机' : '编辑主机', async () => {
        checkHost(h, await c.get<Host>(path))
        if (remove) await commit(() => c.remove(path))
        else saved = await commit(() => c.put<Host>(path, body))
      })
    else saved = await commit(() => c.post<Host>('/hosts', body))
    done.value = true
    success = remove ? '主机已删除' : '主机已保存'
    await sync()
  }).then(async () => {
    if (success && auth.value) {
      if (remove) await router.replace('/hosts')
      else if (saved?.canManage && !saved.hostKeyFp) {
        if (id && same(saved.id, id)) {
          original.value = saved
          f.value = draft(saved)
          done.value = false
          verify()
        } else await router.replace('/host-edit/' + saved.id + '?verify=1')
      } else {
        if (saved && !saved.canManage && !saved.hostKeyFp) success += '，请联系团队管理员核对 SSH 指纹'
        const stop = router.afterEach(() => {
          stop()
          // App 在切换页面时清空上一页的提示。
          void nextTick(() => tell(success))
        })
        return router.back()
      }
      tell(success)
    }
  })
}
const canCheck = computed(() => original.value && !dirty.value)
function verify(test = false) {
  void run(async () => {
    const h = original.value
    if (!h || !canCheck.value) return
    const c = api()
    feedback.value = ''
    if (test && h.hostKeyFp) {
      if (!(await ask('测试 SSH 连接？', identity.value, '测试连接'))) return
      const r = await c.post<{ connected: boolean; errorMessage?: string; durationMs: number }>(
        path + '/test',
        {},
        60000
      )
      feedback.value = r.connected ? '连接正常 · ' + r.durationMs + ' ms' : r.errorMessage || '连接失败'
      return
    }
    const p = await c.post<{
      ok: boolean
      hostKeyFp: string
      hostKeyType: string
      errorMessage?: string
      savedFp?: string
      matchesSaved?: boolean
    }>(path + '/fingerprint', {}, 60000)
    if (!p.ok || !p.hostKeyFp || !p.hostKeyType) throw Error(p.errorMessage || '未能读取主机指纹')
    feedback.value = p.hostKeyType + ' · ' + p.hostKeyFp
    if (p.matchesSaved) {
      feedback.value = '与已保存指纹一致 · ' + feedback.value
      return
    }
    if (
      !(await ask(
        '请从可信渠道独立核对',
        identity.value +
          '\n已保存：' +
          (p.savedFp || '无') +
          '\n本次观测：' +
          feedback.value +
          '\n仅在与你核实的主机指纹一致时保存。',
        '一致并保存',
        true
      ))
    )
      return
    await withLock('HOST', id, '核验指纹', async () => {
      checkHost(h, await c.get<Host>(path))
      await commit(() =>
        c.post(path + '/fingerprint/confirm', {
          hostKeyFp: p.hostKeyFp,
          observedFp: p.hostKeyFp,
          expectedHost: h.host, expectedPort: h.port,
          hostKeyType: p.hostKeyType
        })
      )
    })
    original.value = await c.get<Host>(path)
    feedback.value = '指纹已更新，正在测试连接'
    const result = await c.post<{connected:boolean;errorMessage?:string}>(path + '/test', {}, 60000)
    if (result.connected) {
      const sample = await c.post(path + '/metrics/collect', {}, 60000)
      feedback.value = sample ? '已连接并完成首次采集' : '连接成功，暂未采集到数据'
    } else feedback.value = result.errorMessage || 'SSH 连接失败'
    await sync()
  })
}
if (useRoute().query.verify === '1') {
  watch(original, h => { if (h && !h.hostKeyFp) verify() }, { once: true, flush: 'post' })
}
</script>
<template>
  <Frame :title="id ? '编辑主机' : '新建主机'" :loading="loading || busy" :error="loadError">
    <fieldset class="stack" v-if="!id || original" :disabled="busy || done || uncertain">
      <section class="card stack">
        <h3 class="form-title"><I name="server" :n="18" />连接信息</h3>
        <label>主机名称<input v-model="f.name" maxlength="64" placeholder="便于辨认的名称" /></label>
        <label
          >IP 或域名<input
            v-model="f.host"
            maxlength="128"
            autocapitalize="off"
            spellcheck="false"
            placeholder="不含协议和端口"
        /></label>
        <div class="grid two">
          <label>SSH 端口<input v-model="f.port" type="number" inputmode="numeric" /></label
          ><label>SSH 用户<input v-model="f.username" maxlength="64" autocapitalize="off" /></label>
        </div>
        <label v-if="auth?.enterprise && !id"
          >归属<select v-model="f.teamId">
            <option :value="null">个人</option>
            <option
              v-for="t in teams.filter((x) => x.myRole === 'ADMIN' || x.myRole === 'OPERATOR')"
              :value="t.id"
            >
              {{ t.name }}
            </option>
          </select></label
        >
      </section>
      <section class="card stack">
        <h3 class="form-title"><I name="key-round" :n="18" />SSH 认证</h3>
        <label
          >认证方式<select v-model="f.authType">
            <option value="PASSWORD">密码</option>
            <option value="PRIVATE_KEY">私钥</option>
          </select></label
        >
        <label v-if="f.authType === 'PASSWORD'"
          >SSH 密码<input
            v-model="f.password"
            type="password"
            maxlength="256"
            autocomplete="new-password"
            :placeholder="id ? '目标未变时留空保留' : '输入密码'"
        /></label>
        <template v-else
          ><label
            >SSH 私钥<textarea
              v-model="f.privateKey"
              class="mono"
              rows="4"
              autocomplete="off"
              spellcheck="false"
              autocapitalize="off"
              maxlength="32768"
              :placeholder="id ? '目标未变时留空保留' : '粘贴完整私钥'"
            />
          </label>
          <label
            >私钥口令<input
              v-model="f.passphrase"
              type="password"
              maxlength="4096"
              autocomplete="new-password"
              :disabled="f.clearPassphrase"
          /></label>
          <label class="check" v-if="original?.hasPassphrase"
            ><input
              type="checkbox"
              v-model="f.clearPassphrase"
              @change="f.passphrase = ''"
            />清除旧口令</label
          ></template
        >
        <template v-if="id"
          ><div class="actions">
            <button class="btn" :disabled="!canCheck" @click="verify()">核对指纹</button
            ><button class="btn" :disabled="!canCheck" @click="verify(true)">测试连接</button>
          </div>
          <small v-if="dirty">保存修改后可以验证连接。</small>
          <p class="wrap" v-if="feedback">{{ feedback }}</p></template
        >
      </section>
      <section class="card stack">
        <h3 class="form-title"><I name="tags" :n="18" />资产信息</h3>
        <div class="grid two">
          <label>环境<input v-model="f.env" maxlength="32" /></label
          ><label>机房<input v-model="f.room" maxlength="64" /></label>
        </div>
        <label>负责人<input v-model="f.owner" maxlength="64" /></label
        ><label>标签<input v-model="f.tags" maxlength="255" /></label
        ><label>备注<textarea v-model="f.note" maxlength="255" /></label>
      </section>
      <details class="card" v-if="id">
        <summary class="red">删除主机</summary>
        <button class="btn danger full" :disabled="dirty" @click="save(true)">删除这台主机</button
        ><small v-if="dirty">请先保存或放弃当前修改。</small>
      </details>
    </fieldset>
    <template #bottom
      ><div class="stack full">
        <div class="chip bad" v-if="error" role="alert">{{ error }}</div>
        <button
          class="btn primary full"
          @click="save()"
          :disabled="busy || loading || !!loadError || uncertain || done || !dirty"
        >
          保存主机
        </button>
      </div></template
    >
  </Frame>
</template>
