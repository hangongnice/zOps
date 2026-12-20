<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getDefaultTeam, getMyTeams, setDefaultTeam, type Team } from '@/api/team'

const teams = ref<Team[]>([])
const defaultTeamId = ref<number | null>(null)
const loading = ref(true)
const listError = ref('')
const saving = ref(false)

async function load() {
  loading.value = true
  listError.value = ''
  try {
    const [t, d] = await Promise.all([getMyTeams(), getDefaultTeam()])
    if (t.code !== 0 || d.code !== 0) throw Error(t.message || d.message || '无法读取团队设置')
    teams.value = t.data || []
    if (d.code === 0) {
      defaultTeamId.value = d.data.teamId
      baselineId = d.data.teamId
    }
  } catch (e) {
    listError.value = toErrorText(e, '加载团队设置失败')
  } finally {
    loading.value = false
  }
}

let baselineId: number | null = null
let saveTimer: ReturnType<typeof setTimeout> | null = null

async function save() {
  saving.value = true
  try {
    const r = await setDefaultTeam(defaultTeamId.value)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    baselineId = defaultTeamId.value
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    saving.value = false
  }
}

// 改动后自动保存，停止操作 400ms 再提交
watch(defaultTeamId, (value) => {
  if (loading.value || value === baselineId) return
  if (saveTimer) clearTimeout(saveTimer)
  saveTimer = setTimeout(() => { void save() }, 400)
})

function roleText(role?: string | null): string {
  if (role === 'ADMIN') return '管理员'
  if (role === 'OPERATOR') return '运维'
  if (role === 'READONLY') return '只读'
  return '成员'
}

onMounted(load)
onBeforeUnmount(() => { if(saveTimer) clearTimeout(saveTimer) })
</script>

<template>
  <p v-if="loading" role="status">正在读取团队设置…</p>
  <p v-else-if="listError" role="alert">{{ listError }} <button class="link-btn" @click="load">重试</button></p>
  <section v-else class="sk-card team-card">
    <header class="team-head">
      <h2>团队设置</h2>
      <span class="team-chip">团队版</span>
    </header>
    <p class="team-desc">共享主机、团队通知和审计记录按所属团队区分。修改默认团队不影响个人主机。</p>

    <div v-if="!teams.length" class="team-empty">
      你尚未加入任何团队。到「团队管理」创建团队，或接受别人发来的邀请后再回来设置。
    </div>

    <template v-else>
      <div class="team-role-row">
        <span class="team-label">我的团队</span>
        <div class="team-tags">
          <el-tag v-for="t in teams" :key="t.id" size="small" effect="plain">
            {{ t.name }} · {{ roleText(t.myRole) }}
          </el-tag>
        </div>
      </div>
      <div class="team-default-row">
        <span class="team-label">默认团队</span>
        <el-select
          v-model="defaultTeamId"
          clearable
          placeholder="不设置"
          aria-label="默认团队"
          class="default-team-select"
        >
          <el-option v-for="t in teams" :key="t.id" :label="t.name" :value="t.id" />
        </el-select>
        <span class="team-auto-hint">{{ saving ? '保存中…' : '修改后自动保存' }}</span>
      </div>
    </template>
  </section>
</template>

<style scoped>
.team-card {
  padding: 18px 20px;
}

.team-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.team-head h2 {
  margin: 0;
  font-size: var(--fs-base);
  color: var(--text);
}

.team-chip {
  padding: 3px 9px;
  border-radius: 999px;
  font-size: var(--fs-2xs);
  background: var(--accent-soft);
  color: var(--accent);
}

.team-desc {
  margin: 10px 0 14px;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  line-height: 1.7;
}

.team-empty {
  padding: 16px;
  border: 1px dashed var(--border);
  border-radius: 10px;
  color: var(--text-muted);
  font-size: var(--fs-sm);
}

.team-role-row,
.team-default-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
}

.team-label {
  width: 80px;
  flex-shrink: 0;
  color: var(--text-muted);
  font-size: var(--fs-sm);
}

.team-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.team-default-row { flex-wrap: wrap; }
.default-team-select { width: min(240px, 100%); }
.team-tags { min-width: 0; }
@media (max-width: 540px) {
  .team-default-row, .team-role-row { align-items: flex-start; flex-direction: column; gap: 7px; }
  .default-team-select { width: 100%; }
}
.team-auto-hint { font-size: 12px; color: var(--text-faint); }
</style>
