<template>
  <!--
    按需引入 Element Plus 后，语言包不再由 app.use(ElementPlus, { locale }) 注入，
    改由 el-config-provider 提供（日期选择器、分页等内置文案都走它）。
  -->
  <el-config-provider :locale="zhCn">
    <div v-if="failed" class="runtime-error" role="alert">
      <h1>页面暂时遇到问题</h1>
      <p>请刷新页面恢复。已经提交的任务请先核对状态，避免重复操作。</p>
      <button type="button" @click="reload">刷新页面</button>
    </div>
    <router-view v-else v-slot="{ Component }">
      <Transition name="page" mode="out-in">
        <component :is="Component" />
      </Transition>
    </router-view>
  </el-config-provider>
</template>

<script setup lang="ts">
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { ref, onMounted, onBeforeUnmount } from 'vue'
const failed = ref(false)
const onFailure = () => { failed.value = true }
const reload = () => window.location.reload()
onMounted(() => window.addEventListener('opsmind:ui-error', onFailure))
onBeforeUnmount(() => window.removeEventListener('opsmind:ui-error', onFailure))
</script>

<style>
.runtime-error {
  width: min(520px, calc(100% - 32px));
  margin: 12vh auto;
  padding: clamp(20px, 4vw, 32px);
  box-sizing: border-box;
  color: var(--text);
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: 16px;
  box-shadow: var(--shadow-card);
}
.runtime-error h1 { margin: 0; font-size: 22px; }
.runtime-error p { color: var(--text-muted); line-height: 1.7; margin: 10px 0 20px; }
.runtime-error button {
  background: var(--accent);
  color: var(--bg-card);
  border: 0;
  border-radius: 9px;
  font: inherit;
  font-weight: 550;
  padding: 9px 16px;
  cursor: pointer;
}
.runtime-error button:hover { background: var(--accent-hover); }
</style>
