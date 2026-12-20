<template>
  <div class="sk-page nf-page">
    <section class="sk-card nf-card"><div class="rz-art" aria-hidden="true"></div>
      <p class="nf-code">404</p>
      <h1 class="sk-title">页面不存在</h1>
      <p class="sk-desc">页面地址可能有误，或该页面已被移除。请返回工作台继续操作。</p>
      <div class="nf-actions">
        <button class="sk-btn sk-btn-primary" @click="goHome">回到工作台</button>
        <button class="sk-btn sk-btn-ghost" @click="back">返回上一页</button>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'

const { personal } = useEdition()
const router = useRouter()
const auth = useAuthStore()

function goHome() {
  router.push({ name: auth.admin && !personal.value ? 'platform' : 'overview' })
}

function back() {
  const previous = window.history.state?.back
  if (typeof previous === 'string' && previous.startsWith('/') && !previous.startsWith('//')) router.back()
  else goHome()
}
</script>

<style scoped>
.nf-page {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 60vh;
}

.nf-card {
  width: min(520px, 100%);
  padding: 36px 32px;
  text-align: center;
}

.nf-code {
  margin: 0 0 8px;
  font-family: var(--font-mono);
  font-size: 52px;
  font-weight: var(--fw-num);
  line-height: 1;
  letter-spacing: -0.03em;
  color: var(--accent);
}

.nf-actions {
  display: flex;
  justify-content: center;
  gap: 10px;
  margin-top: 22px;
  flex-wrap: wrap;
}
</style>
