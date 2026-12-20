<script setup lang="ts">
import { computed } from 'vue'
import type { useSettingsBrand } from '@/composables/useSettingsBrand'

const props = defineProps<{ brand: ReturnType<typeof useSettingsBrand>; loaded: boolean; mailReady?: boolean | null; mailPending?: boolean; mailRequired?: boolean; canManageMail?: boolean }>()
const emit = defineEmits<{ configureMail: []; refreshCapabilities: [] }>()
const mailUnknown = computed(() => props.mailRequired && props.mailReady === null && !props.mailPending)
const mailMissing = computed(() => props.brand.registrationEnabled && props.mailRequired && props.mailReady === false)
</script>

<template>
  <section data-settings-category="system" class="sk-card setting-card">
    <div class="card-head"><h3>注册</h3></div>
    <label class="auto-choose-row">
      <input v-model="brand.registrationEnabled" type="checkbox" :disabled="!loaded" />
      <span class="auto-choose-label">允许新用户自助注册</span>
    </label>
    <p v-if="mailRequired && mailReady === false" role="status">
      邮件服务未就绪
      <button v-if="canManageMail" type="button" class="sk-btn sk-btn-quiet" @click="emit('configureMail')">配置邮件服务</button>
    </p>
    <p v-else-if="mailUnknown" role="status">
      邮件服务状态未确认
      <button type="button" class="sk-btn sk-btn-quiet" @click="emit('refreshCapabilities')">重新检测</button>
    </p>
    <div class="card-actions">
      <button type="button" class="sk-btn sk-btn-primary registration-save" :disabled="!loaded || brand.saving || mailMissing" @click="brand.save">
        {{ brand.saving ? '保存中…' : '保存品牌与注册' }}
      </button>
    </div>
  </section>
</template>

