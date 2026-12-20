<script setup lang="ts">
import type { useSettingsMail } from '@/composables/useSettingsMail'

defineProps<{ mailStore: ReturnType<typeof useSettingsMail>; showTemplate?: boolean }>()
</script>

<template>
  <section data-settings-category="notifications" class="sk-card setting-card">
    <div class="card-head"><h3>SMTP 发信设置</h3></div>
    <p v-if="mailStore.mailError" class="danger-bar" role="alert">
      {{ mailStore.mailError }}
      <button type="button" class="link-btn" @click="mailStore.loadMail">重试</button>
    </p>
    <fieldset :disabled="!mailStore.mailLoaded || mailStore.mailLoading || mailStore.mailSaving || mailStore.mailTesting" class="mail-form">
    <div class="ws-row" style="margin-bottom: 12px">
      <span class="ws-state" :class="{ on: mailStore.mail.enabled }">
        {{ mailStore.mail.enabled ? '已开启' : '已关闭' }}
      </span>
      <label class="mail-toggle">
        <input v-model="mailStore.mail.enabled" type="checkbox" />
        启用邮件通知
      </label>
    </div>

    <div class="mail-grid">
      <div class="mail-field">
        <label for="settingview-field-14">SMTP 主机</label>
        <input id="settingview-field-14" v-model="mailStore.mail.smtpHost" placeholder="smtp.qq.com" />
      </div>
      <div class="mail-field">
        <label for="settingview-field-15">端口</label>
        <input id="settingview-field-15" v-model="mailStore.mail.smtpPort" placeholder="465" />
      </div>
      <div class="mail-field">
        <label for="settingview-field-16">加密方式</label>
        <select id="settingview-field-16" v-model="mailStore.mail.smtpSsl">
          <option value="SSL">SSL</option>
          <option value="STARTTLS">STARTTLS</option>
          <option value="NONE">不加密</option>
        </select>
      </div>
      <div class="mail-field">
        <label for="settingview-field-17">发件邮箱</label>
        <input id="settingview-field-17" v-model="mailStore.mail.fromAddress" placeholder="ops@example.com" />
      </div>
      <div class="mail-field">
        <label for="settingview-field-18">授权码</label>
        <input id="settingview-field-18"
          v-model="mailStore.mail.secret"
          type="password"
          :placeholder="mailStore.mail.secretSet ? '已设置，留空表示不修改' : '邮箱的 SMTP 授权码'"
        />
      </div>
    </div>

    <div v-if="showTemplate" class="code-template">
      <h4>验证码邮件模板</h4>
      <div class="mail-field">
        <label for="mail-code-subject">主题</label>
        <input id="mail-code-subject" v-model="mailStore.mail.codeSubject" maxlength="200" />
      </div>
      <div class="mail-field">
        <label for="mail-code-body">正文（{code} 验证码 · {minutes} 有效分钟 · {purpose} 用途 · {systemName} 系统名）</label>
        <textarea id="mail-code-body" v-model="mailStore.mail.codeBody" rows="4" maxlength="10000" />
      </div>
    </div>

    <div class="mail-actions">
      <button class="sk-btn sk-btn-primary" :disabled="mailStore.mailSaving" @click="mailStore.saveMail">
        {{ mailStore.mailSaving ? '保存中…' : '保存邮件配置' }}
      </button>
      <button class="sk-btn" :disabled="mailStore.mailTesting" @click="mailStore.sendTestMail">
        {{ mailStore.mailTesting ? '发送中…' : '发送测试邮件' }}
      </button>
    </div>
    </fieldset>
  </section>
</template>

<style scoped>
.mail-form { min-width: 0; margin: 0; padding: 0; border: 0; }
.code-template { display: grid; gap: 12px; max-width: 860px; margin-top: 24px; }
.code-template h4 { margin: 0; font-size: var(--fs-base); }
.code-template textarea { width: 100%; padding: 10px 12px; box-sizing: border-box; border: 1px solid var(--border); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; resize: vertical; }
</style>
