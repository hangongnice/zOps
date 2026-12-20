<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { formatQuotaMem, submitVmQuotaRequest, type VmMemberQuota } from '@/api/vmQuota'

const props = defineProps<{
  teamId: EntityId | null
  currentQuota?: VmMemberQuota | null
}>()
const open = defineModel<boolean>({ required: true })
const emit = defineEmits<{ submitted: [] }>()

const busy = ref(false)
const errorText = ref('')
const form = ref({
  vms: 2,
  vcpus: 4,
  memoryGiB: 4,
  diskGb: 60,
  reason: '',
})

watch(open, (visible) => {
  if (!visible) return
  errorText.value = ''
  const q = props.currentQuota
  const baseVms = q && q.quotaConfigured ? q.maxVms : 0
  const baseVcpus = q && q.quotaConfigured ? q.maxVcpus : 0
  const baseMemGiB = q && q.quotaConfigured ? Math.max(1, Math.round(q.maxMemoryMb / 1024)) : 0
  const baseDisk = q && q.quotaConfigured ? q.maxDiskGb : 0
  form.value = {
    vms: Math.max(1, baseVms + 1),
    vcpus: Math.max(2, baseVcpus + 2),
    memoryGiB: Math.max(2, baseMemGiB + 2),
    diskGb: Math.max(20, baseDisk + 40),
    reason: '',
  }
})

async function submit() {
  if (props.teamId == null || busy.value) return
  errorText.value = ''
  const { vms, vcpus, memoryGiB, diskGb, reason } = form.value
  const memoryMb = Math.round(memoryGiB * 1024)
  if (!Number.isInteger(vms) || vms < 1 || vms > 1000) {
    errorText.value = '目标虚拟机台数须为 1~1000 的整数'
    return
  }
  if (!Number.isInteger(vcpus) || vcpus < 1 || vcpus > 4096) {
    errorText.value = '目标 vCPU 核数须为 1~4096 的整数'
    return
  }
  if (!Number.isFinite(memoryGiB) || memoryGiB < 0.5 || memoryGiB > 16384) {
    errorText.value = '目标内存须在 0.5~16384 GiB 之间'
    return
  }
  if (!Number.isInteger(diskGb) || diskGb < 1 || diskGb > 1048576) {
    errorText.value = '目标磁盘容量须为 1~1048576 GiB 的整数'
    return
  }
  if (!reason.trim()) {
    errorText.value = '请填写申请理由，审批人需要据此评估资源需求'
    return
  }
  busy.value = true
  try {
    const r = await submitVmQuotaRequest(props.teamId, {
      requestedVms: vms,
      requestedVcpus: vcpus,
      requestedMemoryMb: memoryMb,
      requestedDiskGb: diskGb,
      reason: reason.trim(),
    })
    if (r.code !== 0) {
      errorText.value = r.message || '提交额度申请失败'
      return
    }
    ElMessage.success('虚拟机额度申请已提交，等待团队管理员审批')
    open.value = false
    emit('submitted')
  } catch (e) {
    errorText.value = toErrorText(e, '提交额度申请失败')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="open"
    class="vm-dialog vq-dialog"
    title="申请虚拟机额度"
    width="min(560px, 94vw)"
    align-center
    append-to-body
    :close-on-click-modal="!busy"
    :close-on-press-escape="!busy"
    :show-close="!busy"
  >
    <div class="vq-form">
      <div v-if="currentQuota" class="vq-current">
        <span class="vq-current-label">当前额度（团队内跨宿主机汇总）</span>
        <div class="vq-current-vals">
          <template v-if="currentQuota.unlimited">
            <span>不限额（团队管理员） · 已用 {{ currentQuota.usedVms }} 台 / {{ currentQuota.usedVcpus }} 核 / {{ formatQuotaMem(currentQuota.usedMemoryMb) }} / {{ currentQuota.usedDiskGb }} GiB</span>
          </template>
          <template v-else>
            <span>台数 {{ currentQuota.usedVms }}/{{ currentQuota.maxVms }} 台</span>
            <span>vCPU {{ currentQuota.usedVcpus }}/{{ currentQuota.maxVcpus }} 核</span>
            <span>内存 {{ formatQuotaMem(currentQuota.usedMemoryMb) }}/{{ formatQuotaMem(currentQuota.maxMemoryMb) }}</span>
            <span>磁盘 {{ currentQuota.usedDiskGb }}/{{ currentQuota.maxDiskGb }} GiB</span>
          </template>
        </div>
      </div>

      <div class="vq-grid">
        <div class="vq-field">
          <label for="vm-quota-req-vms">目标最大台数（台）</label>
          <el-input-number id="vm-quota-req-vms" v-model="form.vms" :min="1" :max="1000" :precision="0" :disabled="busy" controls-position="right" />
        </div>
        <div class="vq-field">
          <label for="vm-quota-req-cpu">目标总 vCPU（核）</label>
          <el-input-number id="vm-quota-req-cpu" v-model="form.vcpus" :min="1" :max="4096" :precision="0" :disabled="busy" controls-position="right" />
        </div>
        <div class="vq-field">
          <label for="vm-quota-req-memory">目标总内存（GiB）</label>
          <el-input-number id="vm-quota-req-memory" v-model="form.memoryGiB" :min="0.5" :max="16384" :step="1" :precision="1" :disabled="busy" controls-position="right" />
        </div>
        <div class="vq-field">
          <label for="vm-quota-req-disk">目标总磁盘（GiB）</label>
          <el-input-number id="vm-quota-req-disk" v-model="form.diskGb" :min="1" :max="1048576" :step="10" :precision="0" :disabled="busy" controls-position="right" />
        </div>
      </div>

      <div class="vq-field">
        <label for="vm-quota-req-reason">申请理由</label>
        <el-input
          id="vm-quota-req-reason"
          v-model="form.reason"
          type="textarea"
          :rows="3"
          maxlength="500"
          show-word-limit
          :disabled="busy"
          placeholder="说明业务用途、预计使用周期及所需规格，审批通过后目标额度将自动生效"
        />
      </div>

      <p v-if="errorText" class="vq-error" role="alert">{{ errorText }}</p>
    </div>

    <template #footer>
      <el-button :disabled="busy" @click="open = false">取消</el-button>
      <el-button class="vq-submit" type="primary" :loading="busy" @click="submit">提交审批</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
:global(.vq-dialog) { --el-text-color-placeholder: var(--text-faint); }
.vq-dialog :deep(.el-input),
.vq-dialog :deep(.el-textarea) {
  --el-border-color: var(--text-faint);
  --el-border-color-hover: var(--text-muted);
}
.vq-submit:not(.is-disabled) {
  --el-button-text-color: var(--brand-on);
  --el-button-hover-text-color: var(--brand-on);
  color: var(--brand-on);
}
.vq-form { display: flex; flex-direction: column; gap: 14px; }
.vq-current { padding: 10px 12px; border: 1px solid var(--card-border); border-radius: var(--r-sm); background: var(--bg-subtle); }
.vq-current-label { display: block; font-size: 12px; color: var(--text-muted); margin-bottom: 6px; }
.vq-current-vals { display: flex; flex-wrap: wrap; gap: 6px 14px; font-size: 13px; color: var(--text); font-weight: 500; }
.vq-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.vq-field { display: flex; flex-direction: column; gap: 6px; min-width: 0; font-size: 13px; color: var(--text-muted); }
.vq-field :deep(.el-input-number) { width: 100%; }
.vq-error { margin: 0; color: var(--danger-text, var(--danger)); font-size: 13px; }
@media (max-width: 520px) { .vq-grid { grid-template-columns: 1fr; } }
</style>
