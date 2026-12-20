<script setup lang="ts">
defineProps<{
  form: { oldPassword: string; newPassword: string; confirmPassword: string }
  saving: boolean
}>()

defineEmits<{ save: [] }>()
</script>

<template>
  <section data-settings-category="account" class="sk-card setting-card">
    <div class="card-head"><h3>修改密码</h3></div>
    <div class="row">
      <label for="settingview-field-3">当前密码</label>
      <input id="settingview-field-3" v-model="form.oldPassword" class="ipt" type="password" autocomplete="current-password" />
    </div>
    <div class="row">
      <label for="settingview-field-4">新密码</label>
      <input id="settingview-field-4" v-model="form.newPassword" class="ipt" type="password" autocomplete="new-password" placeholder="至少 8 位，不能是纯数字" />
    </div>
    <div class="row">
      <label for="settingview-field-5">确认新密码</label>
      <input id="settingview-field-5" v-model="form.confirmPassword" class="ipt" type="password" autocomplete="new-password" />
    </div>
    <div class="card-actions">
      <button class="sk-btn sk-btn-primary" :disabled="saving" @click="$emit('save')">
        {{ saving ? '修改中…' : '修改密码' }}
      </button>
    </div>
  </section>
</template>
