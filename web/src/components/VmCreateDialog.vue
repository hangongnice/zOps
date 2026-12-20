<script setup lang="ts">
const props = defineProps<{ title: string; busy: boolean; formId: string; width: string; submitDisabled?: boolean }>()
const open = defineModel<boolean>({ required: true })
</script>

<template>
  <el-dialog
    v-model="open"
    :title="props.title"
    :width="props.width"
    class="vm-create-dialog vm-dialog"
    align-center
    append-to-body
    destroy-on-close
    :show-close="!busy"
    :close-on-press-escape="!busy"
    :close-on-click-modal="false"
  >
    <slot />
    <template #footer>
      <el-button :disabled="busy" @click="open = false">取消</el-button>
      <el-button type="primary" native-type="submit" :form="formId" :loading="busy" :disabled="busy || submitDisabled">创建</el-button>
    </template>
  </el-dialog>
</template>

<style>
.vm-create-dialog .vm-create-form {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.vm-create-dialog .vm-create-field {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 6px;
  min-width: 0;
}
.vm-create-dialog .vm-create-field > label,
.vm-create-dialog .vm-create-field > span:first-child {
  color: var(--text-muted);
  font-size: 14px;
}
.vm-create-dialog .vm-create-field > .el-tag {
  align-self: flex-start;
}
.vm-create-dialog .vm-create-error {
  margin: 0;
  color: var(--danger-text, var(--danger));
}
</style>
