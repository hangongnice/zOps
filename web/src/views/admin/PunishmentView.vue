<script setup lang="ts">
import { toErrorText } from '@/api/http'
import { computed, onActivated, onDeactivated, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listUsers, type PlatformUser } from '@/api/user'
import {
  listPunishments,
  punishUser,
  revokePunishment,
  type PunishmentItem,
} from '@/api/punishment'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'

const items = ref<PunishmentItem[]>([])
const users = ref<PlatformUser[]>([])
const loading = ref(false)
const submitting = ref(false)
const revoking = ref<number | null>(null)
const listError = ref('')
const permanent = ref(false)
let loadVersion = 0
let inactive = false

const form = reactive({
  userId: null as number | null,
  kind: 'BAN' as 'BAN' | 'LIMIT',
  hours: 24,
  reason: '',
})

/** 只能限制普通用户；管理员账号需先降级。 */
const candidates = computed(() => users.value.filter((u) => u.role !== 'ADMIN'))
// 只列记录号供管理员核对。历史状态冲突不能靠刷新列表自动修复。
const conflicts = computed(() => {
  const accounts = new Map(users.value.map(u => [u.id, u]))
  return items.value.filter(p => {
    const user = accounts.get(p.userId)
    return !user || (p.kind === 'BAN' && user.status === 1)
      || (p.kind === 'LIMIT' && user.maxPermissionMode != null && user.maxPermissionMode !== 'plan')
  }).map(p => '#' + p.id)
})
const banCount = computed(() => items.value.filter((i) => i.kind === 'BAN').length)
const limitCount = computed(() => items.value.filter((i) => i.kind === 'LIMIT').length)
const DURATION_PRESETS = [
  { label: '1 小时', hours: 1 },
  { label: '24 小时', hours: 24 },
  { label: '7 天', hours: 168 },
  { label: '30 天', hours: 720 },
]
const REASON_PRESETS = [
  '反复尝试执行强制禁止的高危命令',
  '未经团队审批直接变更核心生产主机',
  '账号存在异常来源登录风险，临时风控处置',
]

function fmt(iso?: string | null) {
  return iso && Number.isFinite(Date.parse(iso)) ? new Date(iso).toLocaleString('zh-CN') : '—'
}

function kindLabel(kind: string) {
  return kind === 'BAN' ? '封禁（禁止登录）' : '降权（仅限 AI 规划）'
}

async function load() {
  const version = ++loadVersion
  loading.value = true
  listError.value = ''
  try {
    const [p, u] = await Promise.all([listPunishments(), listUsers()])
    if (version !== loadVersion) return
    if (p.code !== 0) throw new Error(p.message || '限制列表读取失败')
    if (u.code !== 0) throw new Error(u.message || '账号列表读取失败')
    items.value = p.data || []
    users.value = u.data || []
  } catch (e) {
    // 固定文案会把「没权限 / 超时」都说成「后端没启动」，改用拦截器翻译后的原因
    if (version === loadVersion) listError.value = toErrorText(e, '加载失败，请重新读取账号与限制记录')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

async function submit() {
  if (submitting.value || loading.value || listError.value || revoking.value !== null) return
  if (!form.userId) {
    ElMessage.warning('请选择要限制的账号')
    return
  }
  if (!form.reason.trim()) {
    ElMessage.warning('请填写限制原因')
    return
  }
  const { userId, kind, hours } = form
  const reason = form.reason.trim()
  const account = candidates.value.find(u => u.id === userId)
  if (!account) { ElMessage.warning('请重新选择有效账号'); return }
  const end = Date.now() + hours * 3600000
  if (!permanent.value && (!Number.isSafeInteger(hours) || hours <= 0 || end > Date.parse('9999-12-31T23:59:59Z'))) {
    ElMessage.warning('请输入有效的正整数小时，或明确选择永久限制')
    return
  }
  const duration = permanent.value ? { permanent: true as const } : { hours }
  const period = permanent.value ? '永久，不会自动解除' : hours + ' 小时，预计 ' + new Date(end).toLocaleString('zh-CN') + ' 到期'
  submitting.value = true
  try {
    try {
      await ElMessageBox.confirm(
        '账号「' + account.username + '」 · ' + kindLabel(kind) + ' · ' + period + '。原因：' + reason,
        '执行限制',
        { type: 'warning', confirmButtonText: permanent.value ? '确认永久限制' : '执行', cancelButtonText: '取消' },
      )
    } catch { return }
    const r = await punishUser({ userId, kind, ...duration, reason })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('账号限制已生效')
    form.userId = null
    form.reason = ''
    permanent.value = false
    form.hours = 24
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败'))
  } finally {
    submitting.value = false
  }
}

async function revoke(p: PunishmentItem) {
  if (revoking.value !== null || submitting.value) return
  revoking.value = p.id
  try {
    await ElMessageBox.confirm(
      `解除对「${p.username}」的${p.kind === 'BAN' ? '封禁' : '降权'}？将按限制前状态和后续变更核对恢复。`,
      '解除限制',
      { type: 'warning', confirmButtonText: '解除', cancelButtonText: '取消' },
    )
  } catch {
    revoking.value = null
    return // 用户点了取消
  }
  try {
    const r = await revokePunishment(p.id)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已解除')
    await load()
  } catch (e) {
    // 取消确认框和请求失败要分开处理：以前两者共用一个 catch，
    // 断网/超时会被前成「用户取消」静默吞掉，界面什么都不提示。
    ElMessage.error(toErrorText(e, '解除失败，请稍后再试'))
  } finally {
    revoking.value = null
  }
}

onMounted(load)
onDeactivated(() => { inactive = true })
onActivated(() => {
  if (inactive) void load()
  inactive = false
})
</script>

<template>
  <div class="sk-page">
    <div class="sk-body">
      <ResourceHeading title="账号封禁与限制">
        <template #badge>
          <span class="pn-pill">生效中 {{ items.length }} 条</span>
          <span v-if="banCount" class="pn-pill is-danger">封禁 {{ banCount }}</span>
          <span v-if="limitCount" class="pn-pill is-warn">降权 {{ limitCount }}</span>
        </template>
        <template #meta>封禁会禁止登录。降权仅限制 AI 执行模式，不影响其他运维权限。</template>
        <template #actions>
          <button class="sk-btn" :disabled="loading" @click="load">刷新</button>
        </template>
      </ResourceHeading>

      <PanelCard title="新建限制" hint="仅支持普通账号，提交前请核对限制类型和期限。">
        <div class="form-grid">
          <div class="field">
            <label>目标账号</label>
            <el-select
              v-model="form.userId"
              filterable
              clearable
              placeholder="输入账号或昵称搜索"
              style="width: 100%"
            >
              <el-option
                v-for="u in candidates"
                :key="u.id"
                :value="u.id"
                :label="`${u.nickname || u.username}（${u.username}）`"
              />
            </el-select>
          </div>
          <div class="field">
            <label for="punishmentview-field-1">限制类型</label>
            <select id="punishmentview-field-1" v-model="form.kind">
              <option value="BAN">封禁（禁止登录）</option>
              <option value="LIMIT">降权（仅限 AI 规划）</option>
            </select>
          </div>
          <div class="field">
            <label for="punishmentview-field-2">{{ permanent ? '限制时长' : '限制时长（小时）' }}</label>
            <input v-if="permanent" id="punishmentview-field-2" value="永久，不会自动解除" readonly />
            <input v-else id="punishmentview-field-2" v-model.number="form.hours" type="number" min="1" step="1" />
            <div class="pn-chips">
              <button v-for="d in DURATION_PRESETS" :key="d.label" type="button" class="pn-chip" :class="{ on: !permanent && form.hours === d.hours }" @click="permanent = false; form.hours = d.hours">{{ d.label }}</button>
              <button type="button" class="pn-chip" :class="{ on: permanent }" :aria-pressed="permanent" @click="permanent = !permanent">永久</button>
            </div>
          </div>
          <div class="field field-wide">
            <label for="punishmentview-field-3">限制原因</label>
            <input id="punishmentview-field-3" v-model="form.reason" placeholder="例如：反复尝试执行强制禁止的命令" maxlength="500" />
            <div class="pn-chips">
              <button v-for="r in REASON_PRESETS" :key="r" type="button" class="pn-chip" @click="form.reason = r">{{ r }}</button>
            </div>
          </div>
        </div>
        <div class="actions">
          <button class="sk-btn sk-btn-primary" :disabled="submitting || loading || !!listError || revoking !== null" @click="submit">
            {{ submitting ? '执行中…' : '执行限制' }}
          </button>
          <span class="foot-hint">支持定时自动解除，所有变更将同步至日志审计。</span>
        </div>
      </PanelCard>

      <p v-if="!loading && !listError && conflicts.length" role="alert" class="foot-hint">
      限制记录 {{ conflicts.join('、') }} 与当前账号状态不符或账号不可见，请逐条核对。系统不会自动更改状态。
    </p>
    <PanelCard title="生效中的限制" :hint="`${items.length} 条`" flush>
        <PanelState v-if="loading" kind="loading" title="正在读取限制记录…" />
        <PanelState v-else-if="listError" kind="error" title="无法读取限制记录" :message="listError" @retry="load" />
        <p v-else-if="!items.length" class="empty-limits">暂无受限账号</p>
        <el-table v-else :data="items" style="width: 100%">
          <el-table-column label="账号" min-width="150" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="uname">{{ row.nickname || row.username }} · #{{ row.id }}</div>
              <div class="ulogin">{{ row.username }}</div>
            </template>
          </el-table-column>
          <el-table-column label="类型" width="150">
            <template #default="{ row }">
              <PanelStatus
                :status="row.kind === 'BAN' ? 'blocked' : 'paused'"
                :label="kindLabel(row.kind)"
              />
            </template>
          </el-table-column>
          <el-table-column prop="reason" label="原因" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">{{ row.reason || '—' }}</template>
          </el-table-column>
          <el-table-column label="开始" width="170">
            <template #default="{ row }">{{ fmt(row.startAt) }}</template>
          </el-table-column>
          <el-table-column label="到期" width="170">
            <template #default="{ row }">{{ row.expireAt == null ? '永久' : fmt(row.expireAt) }}</template>
          </el-table-column>
          <el-table-column prop="operator" label="操作者" width="110" show-overflow-tooltip />
          <el-table-column label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <button class="link-btn" :disabled="submitting || revoking !== null" @click="revoke(row)">{{ revoking === row.id ? '解除中…' : '解除' }}</button>
            </template>
          </el-table-column>
        </el-table>
      </PanelCard>
    </div>
  </div>
</template>

<style scoped>
.empty-limits { margin: 0; padding: 20px; color: var(--text-muted); text-align: center; }
.pn-pill { padding: 2px 9px; border-radius: 999px; background: var(--bg-subtle); border: 1px solid var(--border); color: var(--text-muted); font-size: 12px; font-weight: 500; }
.pn-pill.is-danger { border-color: var(--danger-border); background: var(--danger-soft); color: var(--danger-text, var(--danger)); }
.pn-pill.is-warn { border-color: var(--warn-border); background: var(--warn-soft); color: var(--warn-text, var(--warn)); }

.pn-chips { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 2px; }
.pn-chip { padding: 2px 9px; border: 1px solid var(--border); border-radius: 999px; background: var(--bg-subtle); color: var(--text-muted); font: inherit; font-size: 11.5px; cursor: pointer; }
.pn-chip:hover { border-color: var(--accent-border); color: var(--accent); background: var(--accent-soft); }
.pn-chip.on { border-color: var(--accent); background: var(--accent-soft); color: var(--accent); font-weight: 600; }

.actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-top: 16px; }
.foot-hint { margin: 0; font-size: var(--fs-xs); color: var(--text-faint); }

.form-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px 14px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-wide {
  grid-column: 1 / -1;
}

.field > label {
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.field input,
.field select {
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
}

.actions {
  margin-top: 14px;
}

.foot-hint {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.uname {
  font-weight: 600;
  color: var(--text);
}

.ulogin {
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

@media (max-width: 900px) {
  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
