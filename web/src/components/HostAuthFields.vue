<script setup lang="ts">
import { computed, watch } from 'vue'
import type { Host, HostForm } from '@/api/host'

const props = defineProps<{ form: HostForm; host?: Host }>()
const needsSecret = computed(() => !props.host || props.form.authType !== (props.host.authType ?? 'PASSWORD'))
const keepsKey = computed(() => props.host?.authType === 'PRIVATE_KEY' && props.form.authType === 'PRIVATE_KEY')
watch(() => props.form.clearPassphrase, clear => {
  if (clear) props.form.passphrase = ''
}, { flush: 'sync', immediate: true })
</script>

<template>
  <el-form-item label="认证方式">
    <el-radio-group v-model="form.authType" aria-label="SSH 认证方式">
      <el-radio-button value="PASSWORD">密码</el-radio-button>
      <el-radio-button value="PRIVATE_KEY">私钥</el-radio-button>
    </el-radio-group>
  </el-form-item>
  <el-form-item v-if="form.authType !== 'PRIVATE_KEY'" label="密码" prop="password"
    :rules="[{ required: needsSecret, message: '请填写 SSH 登录密码', trigger: 'blur' }]">
    <el-input v-model="form.password" type="password" show-password :maxlength="256" autocomplete="new-password"
      :placeholder="needsSecret ? 'SSH 登录密码' : '留空表示不修改密码'" />
  </el-form-item>
  <template v-else>
    <el-form-item label="SSH 私钥" prop="privateKey"
      :rules="[{ required: needsSecret, message: '请填写 SSH 私钥', trigger: 'blur' }]">
      <el-input v-model="form.privateKey" type="textarea" :rows="4" :maxlength="32768"
        autocomplete="off" autocapitalize="off" :spellcheck="false"
        :placeholder="keepsKey ? '已保存私钥，留空保持不变' : '粘贴 SSH 私钥'" />
    </el-form-item>
    <el-form-item label="私钥口令" prop="passphrase">
      <el-input v-model="form.passphrase" type="password" show-password :maxlength="4096"
        autocomplete="new-password" :disabled="form.clearPassphrase"
        :placeholder="keepsKey && host?.hasPassphrase ? '已保存口令，留空保持不变' : '未加密可留空'" />
      <el-checkbox v-if="keepsKey && host?.hasPassphrase" v-model="form.clearPassphrase">清除已存口令</el-checkbox>
    </el-form-item>
  </template>
</template>
