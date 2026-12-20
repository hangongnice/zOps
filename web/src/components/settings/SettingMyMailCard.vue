<script setup lang="ts">
import type { useSettingsMail } from '@/composables/useSettingsMail'

defineProps<{ mailStore: ReturnType<typeof useSettingsMail>; canManageSmtp?: boolean; canReceiveSecurity?: boolean }>()
</script>

<template>
  <section data-settings-category="notifications" class="sk-card setting-card">
    <div class="card-head">
      <h3>邮件提醒</h3>
    </div>
    <p v-if="!mailStore.myMail.globalEnabled" class="danger-bar">
      <span class="db-icon" aria-hidden="true">!</span>
      <span>{{ canManageSmtp ? 'SMTP 未启用或配置不完整，请先完成发信设置。' : 'SMTP 未启用或配置不完整，请联系平台管理员。' }}</span>
    </p>
    <div class="mail-row">
      <label class="mail-check">
        <input v-model="mailStore.myMail.enabled" type="checkbox" />
        启用邮件提醒
      </label>
      <input
        v-model="mailStore.myMail.address"
        class="mail-input"
        aria-label="通知收件邮箱"
        :placeholder="mailStore.myMail.defaultAddress
          ? `通知邮箱（默认：${mailStore.myMail.defaultAddress}）`
          : '请输入通知邮箱，例如 name@example.com'"
      />
      <button class="sk-btn sk-btn-primary" :disabled="mailStore.myMailSaving" @click="mailStore.saveMyMailSettings">
        {{ mailStore.myMailSaving ? '保存中…' : '保存' }}
      </button>
      <button class="sk-btn" :disabled="mailStore.myMailTesting" @click="mailStore.sendMyTestMail">
        {{ mailStore.myMailTesting ? '发送中…' : '发送测试邮件' }}
      </button>
    </div>
    <fieldset class="mail-events" aria-label="接收邮件提醒的场景" :disabled="!mailStore.myMail.enabled">
      <label><input v-model="mailStore.myMail.events" type="checkbox" value="alert" />主机告警</label>
      <label><input v-model="mailStore.myMail.events" type="checkbox" value="inspection" />巡检异常与恢复</label>
      <label v-if="canReceiveSecurity"><input v-model="mailStore.myMail.events" type="checkbox" value="security" />安全告警</label>
    </fieldset>
  </section>
</template>

<style scoped>
.mail-events { display: flex; flex-wrap: wrap; gap: 12px 24px; margin: 16px 0 0; padding: 0; border: 0; }
.mail-events label { display: inline-flex; align-items: center; gap: 6px; }
.mail-events input { accent-color: var(--accent); }
</style>
