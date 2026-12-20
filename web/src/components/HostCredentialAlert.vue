<script setup lang="ts">
/**
 * 主机密码用不了时的整块提示。
 *
 * <p>只把后端那句「没有可用的登录口令」原样显示出来，用户不知道下一步做什么；
 * 这里统一给出原因、做法和一个直接跳到主机编辑的按钮。
 * 放在组件里而不是各页各写一遍，是为了让容器/虚拟机/磁盘/防火墙这些页面
 * 说同一句话、点同一个地方。
 */
import { useRouter } from 'vue-router'
import { CREDENTIAL_FIX_HINT } from '@/utils/credentialError'

withDefaults(defineProps<{
  /** 后端返回的原始错误文本，作为补充说明显示 */
  message?: string
  /** 可选：直接定位到这台主机 */
  hostId?: number | null
}>(), {
  message: '',
  hostId: null,
})

const router = useRouter()

function goFix() {
  router.push({ name: 'hosts' })
}
</script>

<template>
  <div class="cred-alert" role="alert">
    <span class="cred-icon" aria-hidden="true">
      <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor"
        stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
        <rect x="4" y="10" width="16" height="10" rx="2" />
        <path d="M8 10V7a4 4 0 0 1 8 0v3" />
        <path d="M12 14v2" />
      </svg>
    </span>
    <div class="cred-main">
      <h3>该主机保存的密码不可用</h3>
      <p>{{ CREDENTIAL_FIX_HINT }}</p>
      <p v-if="message" class="cred-raw">{{ message }}</p>
    </div>
    <button class="sk-btn sk-btn-primary" @click="goFix">去主机管理修改</button>
  </div>
</template>

<style scoped>
.cred-alert {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 16px 18px;
  border: 1px solid var(--warn-border);
  border-radius: var(--r-md);
  background: var(--warn-soft);
}

.cred-icon {
  flex: none;
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: rgb(230 162 60 / 0.16);
  color: var(--warn-text, var(--warn));
}

.cred-main {
  flex: 1;
  min-width: 0;
}

.cred-main h3 {
  margin: 0 0 4px;
  font-size: 14px;
  font-weight: 600;
  color: var(--text);
}

.cred-main p {
  margin: 0;
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text-muted);
}

.cred-raw {
  margin-top: 4px !important;
  color: var(--text-faint) !important;
  word-break: break-all;
}

.cred-alert :deep(.sk-btn) {
  flex: none;
  margin-top: 2px;
}
</style>
