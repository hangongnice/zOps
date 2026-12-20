<script setup lang="ts">
import { computed, ref } from 'vue'
import BrandMark from '@/components/BrandMark.vue'
import type { PublicSetting } from '@/api/setting'

const props = defineProps<{ setting: PublicSetting }>()
const failedLogoUrl = ref('')
const shortName = computed(() => props.setting.shortName?.trim() || '智维')
const customLogo = computed(() => props.setting.logoType === 'image' ? props.setting.logoUrl : '')
</script>

<template>
  <main class="login-page ridge-auth">
    <div class="auth-layout">
      <aside class="auth-aside" aria-label="平台介绍">
        <header class="auth-brand">
          <img v-if="customLogo && customLogo !== failedLogoUrl" :src="customLogo" alt="" class="custom-logo"
            @error="failedLogoUrl = customLogo || ''" />
          <span v-else-if="setting.logoEmoji" class="brand-emoji" aria-hidden="true">{{ setting.logoEmoji }}</span>
          <BrandMark v-else :size="36" />
          <span class="brand-name">{{ shortName }}</span>
        </header>

        <div class="intro">
          <p class="intro-title"><strong>服务器运维工作台</strong></p>
          <p class="intro-detail">查看主机状态，追踪告警，协同 AI 排查故障。</p>
        </div>
        <div class="server-art rz-art" aria-hidden="true"></div>
        <p class="platform-name">{{ setting.systemName || shortName }}</p>
      </aside>
      <div class="auth-panel">
        <div class="auth-form"><slot /></div>
      </div>
    </div>
  </main>
</template>

<style scoped>
.login-page{display:flex;min-height:0;height:100%;overflow:auto;box-sizing:border-box;color:var(--text)}
.auth-layout{display:grid;flex:none;margin:auto;overflow:hidden;box-sizing:border-box}
.auth-aside{isolation:isolate;position:relative;min-width:0;overflow:hidden}
.auth-brand,.auth-panel{display:flex;align-items:center;min-width:0;gap:11px}
.auth-brand{flex-wrap:wrap}.brand-name{font-weight:580;overflow-wrap:anywhere}
.auth-panel{justify-content:center}
.custom-logo{max-width:120px;max-height:46px}.brand-emoji{font-size:28px}
.auth-form{width:100%;min-width:0;max-width:400px}
.intro-title{margin:0}
</style>
