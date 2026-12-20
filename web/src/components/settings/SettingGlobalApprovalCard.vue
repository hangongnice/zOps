<script setup lang="ts">
import { ref } from 'vue'
import MdContent from '@/components/MdContent.vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { updateSetting, type ApprovalModeOption } from '@/api/setting'

const props = defineProps<{
  compact?: boolean
  modes: ApprovalModeOption[]
  modelValue: string
}>()
const emit = defineEmits<{ 'update:modelValue': [string] }>()

const saving = ref(false)
const renderKey = ref(0)

async function pick(value: string) {
  if (value === props.modelValue || saving.value) return
  if (value === 'fullAuto') {
    try {
      await ElMessageBox.confirm(
        '全局切到「全自动完全放行」后，部署模式下将跳过 AI 自审与人工弹窗直接执行常规与危险变更，并同步开启团队版全自动放行总开关；目标主机仍必须先开启「文件版本」自动保护以便回滚。确定设为全局默认吗？',
        '启用全局「全自动完全放行」',
        { type: 'warning', confirmButtonText: '确认启用', cancelButtonText: '取消' },
      )
    } catch {
      renderKey.value++
      return
    }
  } else if (value === 'auto') {
    try {
      await ElMessageBox.confirm(
        '全局切到「自动 + AI 自审」后，未单独设置的用户都会按此模式执行：低风险写命令直接执行，中风险在明确授权后放行，高风险拒绝。确定吗？',
        '启用全局自动执行',
        { type: 'warning', confirmButtonText: '确认启用', cancelButtonText: '取消' },
      )
    } catch {
      renderKey.value++
      return
    }
  }
  saving.value = true
  try {
    const r = await updateSetting({ approvalMode: value })
    if (r.code === 0) {
      emit('update:modelValue', value)
      ElMessage.success('全局默认审批模式已更新')
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    saving.value = false
    renderKey.value++
  }
}
</script>

<template>
  <section data-settings-category="execution" class="sk-card setting-card global-approval-card">
    <div v-if="!compact" class="card-head">
      <h3>全局默认审批模式</h3>
      <span class="mode-current-pill">
        当前默认：<b>{{ modes.find((m) => m.value === modelValue)?.label || modelValue }}</b>
      </span>
    </div>
    <p v-if="compact" class="compact-hint">适用于未单独配置的账号，个人可在模型设置中选择更严格的模式。</p>
    <p v-else class="theme-hint setting-hint">
      新用户和未单独配置的账号默认遵循此处策略；个人可在「模型设置 → 审批模式」选择更保守的模式，但不能越过全局上限。
    </p>
    <label v-if="compact && modes.length" class="compact-mode">
      <span>审批模式</span>
      <select :key="renderKey" :value="modelValue" :disabled="saving" @change="pick(($event.target as HTMLSelectElement).value)">
        <option v-for="m in modes" :key="m.value" :value="m.value">{{ m.label }}</option>
      </select>
    </label>
    <div v-else-if="modes.length" :key="renderKey" class="modes-grid">
      <label
        v-for="m in modes"
        :key="m.value"
        class="mode-card"
        :class="{
          on: modelValue === m.value,
          danger: m.risk === '高' || m.risk === '极高',
          'is-full-auto': m.value === 'fullAuto',
        }"
      >
        <input
          type="radio"
          name="globalApprovalMode"
          :value="m.value"
          :checked="modelValue === m.value"
          :disabled="saving"
          @change="pick(m.value)"
        />
        <div class="mode-body">
          <div class="mode-title">
            <span class="mode-label">{{ m.label }}</span>
            <span v-if="m.recommended === 'true'" class="tag rec">推荐</span>
            <span v-if="m.risk === '高' || m.risk === '极高'" class="tag risk">
              {{ m.risk === '极高' ? '极高风险' : '高风险' }}
            </span>
          </div>
          <MdContent class="mode-desc" :text="m.desc" />
        </div>
      </label>
    </div>
    <p v-else class="mode-loading">审批模式列表加载中…</p>
  </section>
</template>

<style scoped>
.mode-current-pill {
  padding: 3px 11px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12px;
  white-space: nowrap;
}
.mode-current-pill b { font-weight: 600; }
.setting-hint {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--text-muted);
  line-height: 1.55;
}
.modes-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.mode-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 14px 16px;
  border: 1px solid var(--border-strong);
  border-radius: 8px;
  background: var(--bg-subtle);
  cursor: pointer;
  transition: border-color var(--dur-fast), background var(--dur-fast), box-shadow var(--dur-fast);
}
.mode-card:hover {
  border-color: var(--accent-border);
  background: var(--bg-card);
}
.mode-card.on {
  border-color: var(--accent);
  background: color-mix(in srgb, var(--accent-soft) 65%, var(--bg-card));
  box-shadow: 0 2px 10px rgb(0 94 235 / 0.08);
}
.mode-card.danger.on {
  border-color: var(--danger);
  background: color-mix(in srgb, var(--danger-soft) 65%, var(--bg-card));
}
.mode-card.is-full-auto {
  grid-column: 1 / -1;
}
.mode-card input[type='radio'] {
  margin-top: 3px;
  accent-color: var(--accent);
  flex: none;
}
.mode-body {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.mode-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.mode-label {
  font-size: 14px;
  font-weight: 600;
  color: var(--text);
}
.tag {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 500;
}
.tag.rec {
  background: var(--success-soft);
  color: var(--success);
}
.tag.risk {
  background: var(--danger-soft);
  color: var(--danger-text, var(--danger));
}
.mode-desc {
  font-size: 12.5px;
  color: var(--text-muted);
  line-height: 1.55;
}
.mode-desc :deep(p) { margin: 0; }
.mode-loading {
  margin: 0;
  color: var(--text-muted);
  font-size: 13px;
}
@media (max-width: 860px) {
  .modes-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
