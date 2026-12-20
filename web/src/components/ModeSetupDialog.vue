<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { saveDeploymentMode, type DeploymentMode } from '@/api/system'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'chosen', m: 'personal' | 'enterprise'): void
}>()

const open = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v),
})

const choice = ref<'personal' | 'enterprise' | ''>('')
const saving = ref(false)

watch(open, (v) => {
  if (v) choice.value = ''
})

async function confirm() {
  if (!choice.value || saving.value) return
  const mode = choice.value as Exclude<DeploymentMode, ''>
  saving.value = true
  try {
    const r = await saveDeploymentMode(mode)
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    emit('chosen', mode)
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存运行模式失败'))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="open"
    width="min(720px, 94vw)"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :show-close="false"
    append-to-body
    align-center
  >
    <template #header>
      <div class="ms-head">
        <span class="ms-title">请选择当前用途</span>
        <p class="ms-hint">
          请选择个人用途还是团队用途。
          选定后可以随时在「设置」里改。
        </p>
      </div>
    </template>

    <div class="ms-cards">
      <button
        class="ms-card"
        :class="{ on: choice === 'personal' }"
        @click="choice = 'personal'"
      >
        <span class="ms-badge">推荐</span>
        <span class="ms-name">个人用途</span>
        <p class="ms-desc">一个人用全部功能：诊断、终端、巡检都在同一个账号里。</p>
        <ul class="ms-list">
          <li>普通账号直接使用，无需分配团队角色</li>
          <li>运维和系统设置由同一个账号管理</li>
          <li>团队账号和历史记录会保留</li>
        </ul>
      </button>

      <button
        class="ms-card"
        :class="{ on: choice === 'enterprise' }"
        @click="choice = 'enterprise'"
      >
        <span class="ms-name">企业用途</span>
        <p class="ms-desc">按团队分配角色与资产权限。</p>
        <ul class="ms-list">
          <li>带后台：账号、权限、模型、审计、系统设置</li>
          <li>组长管理本组，组员按授权使用主机</li>
          <li>可开堡垒机能力：会话录像、在线会话、时段限制、按资产授权</li>
        </ul>
      </button>
    </div>

    <template #footer>
      <div class="ms-foot">
        <span v-if="!choice" class="ms-tip">先选一个再确认</span>
        <el-button type="primary" :disabled="!choice" :loading="saving" @click="confirm">
          确认
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.ms-head {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ms-title {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text);
}

.ms-hint {
  margin: 0;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  line-height: 1.6;
}

.ms-cards {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.ms-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 18px 16px;
  text-align: left;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  font: inherit;
  color: var(--text);
  cursor: pointer;
  transition: border-color 0.15s var(--ease-out), background 0.15s var(--ease-out);
}

.ms-card:hover {
  border-color: var(--border-strong);
}

.ms-card.on {
  border-color: var(--accent);
  background: var(--accent-soft, rgba(64, 128, 255, 0.08));
}

.ms-badge {
  position: absolute;
  top: 12px;
  right: 12px;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--accent);
  color: var(--bg-card);
  font-size: var(--fs-2xs);
}

.ms-name {
  font-size: var(--fs-base);
  font-weight: 600;
}

.ms-desc {
  margin: 0;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  line-height: 1.6;
}

.ms-list {
  margin: 0;
  padding-left: 16px;
  color: var(--text-faint);
  font-size: var(--fs-xs);
  line-height: 1.8;
}

.ms-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}

.ms-tip {
  color: var(--text-faint);
  font-size: var(--fs-xs);
}
</style>
