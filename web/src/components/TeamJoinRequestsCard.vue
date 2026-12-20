<script setup lang="ts">
import { ref, watch } from 'vue'
import { listTeamJoinRequests, reviewTeamJoinRequest, type TeamJoinRequest } from '@/api/registration'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
const props = defineProps<{ teamId: number }>()
const emit = defineEmits<{ (event: 'reviewed'): void }>()
const rows = ref<TeamJoinRequest[]>([])
const error = ref('')
const busy = ref(false)
const loading = ref(true)
async function load() {
  const id = props.teamId; error.value = ''; loading.value = true
  try {
    const r = await listTeamJoinRequests(id)
    if (props.teamId !== id) return
    if (r.code !== 0) throw new Error(r.message)
    rows.value = r.data
  } catch (e) { if (props.teamId === id) error.value = toErrorText(e, '入组申请读取失败') }
  finally { if (props.teamId === id) loading.value = false }
}
async function review(id: number, approve: boolean) {
  busy.value = true
  try {
    const r = await reviewTeamJoinRequest(props.teamId, id, approve)
    if (r.code !== 0) throw new Error(r.message)
    await load(); emit('reviewed')
  } catch (e) { ElMessage.error(toErrorText(e, '审核失败')) }
  finally { busy.value = false }
}
watch(() => props.teamId, () => { rows.value = []; void load() }, { immediate: true })
</script>

<template>
  <section class="sk-card join-requests">
    <div class="sk-card-head"><h2 class="sk-card-title">入组申请</h2>
      <span v-if="loading" role="status">正在加载…</span>
      <span v-else-if="!error">{{ rows.length ? rows.length + ' 条待审核' : '暂无待审核申请' }}</span>
    </div>
    <p v-if="error" role="alert">{{ error }} <button class="sk-btn" @click="load">重试</button></p>
    <el-table v-if="rows.length && !loading && !error" :data="rows" empty-text="暂无待审核申请">
      <el-table-column prop="username" label="账号" min-width="160" />
      <el-table-column prop="nickname" label="昵称" min-width="160" />
      <el-table-column label="加入角色" width="110"><template #default>组员</template></el-table-column>
      <el-table-column label="操作" width="160"><template #default="{ row }">
        <button class="sk-btn sk-btn-primary" :disabled="busy" @click="review(row.id, true)">通过</button>
        <button class="sk-btn" :disabled="busy" @click="review(row.id, false)">拒绝</button>
      </template></el-table-column>
    </el-table>
  </section>
</template>

<style scoped>
.join-requests span{font-size:13px;color:var(--text-muted)}
.sk-btn + .sk-btn { margin-left: 8px; }
</style>
