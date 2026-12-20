<script setup lang="ts">
import { ref, watch, nextTick } from 'vue'
import I from './I.vue'
import {
  latest,
  updateOpen,
  checking,
  downloading,
  progress,
  updateError,
  installerOpened,
  origin,
  custom,
  installedVersion,
  checkUpdate,
  installUpdate,
  sourceChange
} from '../lib/updates'
const dialog = ref<HTMLDialogElement>()
const field = ref('')
watch(updateOpen, async (open) => {
  if (open) {
    field.value = custom.value
    await nextTick()
    dialog.value?.showModal()
  } else dialog.value?.close()
})
function close() {
  if (!downloading.value) updateOpen.value = false
}
</script>
<template>
  <dialog ref="dialog" class="update-dialog" aria-labelledby="update-title" @cancel.prevent="close">
    <div class="between">
      <h2 id="update-title">{{ latest?.available ? '发现新版本 ' + latest.version : '应用更新' }}</h2>
      <button class="back" aria-label="关闭更新" :disabled="downloading" @click="close">
        <I name="x" />
      </button>
    </div>
    <div class="sub">
      已安装 {{ installedVersion }}
      <span v-if="latest?.bytes"> · 更新包 {{ (latest.bytes / 1048576).toFixed(2) }} MB</span>
    </div>
    <p v-if="checking" role="status">正在检查更新…</p>
    <template v-else-if="latest?.available">
      <p class="wrap">{{ latest.notes }}</p>
      <template v-if="downloading"
        ><progress :value="progress" max="100" />
        <div role="status">
          {{ progress === 100 ? '正在校验安装包…' : '正在下载 ' + progress + '%' }}
        </div></template
      >
      <p v-else class="sub">
        {{
          installerOpened
            ? '已打开系统安装界面。若取消安装，可以继续安装。'
            : '安装会重启应用，请先保存草稿并结束终端会话。首次更新时，系统可能要求允许 zOps 安装应用。'
        }}
      </p>
    </template>
    <p v-else-if="latest" class="green">已是最新版本</p>
    <p v-if="updateError" role="alert" class="chip bad">{{ updateError }}</p>
    <details v-if="!downloading" class="source">
      <summary>更新来源</summary>
      <p class="sub">{{ origin || '尚未设置' }} · 留空时仅使用构建时配置的更新服务</p>
      <label
        >自定义更新服务地址<input
          type="url"
          aria-label="更新服务地址"
          v-model="field"
          autocapitalize="off"
          placeholder="https://ops.example.com"
          :disabled="checking"
      /></label>
      <button class="link" :disabled="checking" @click="sourceChange(field)">保存并检查</button>
    </details>
    <div class="actions">
      <button class="btn" :disabled="downloading" @click="close">
        {{ latest?.available ? '稍后' : '关闭' }}
      </button>
      <button
        v-if="latest?.available"
        class="btn primary wide"
        :disabled="downloading"
        @click="installUpdate"
      >
        {{ downloading ? '准备安装…' : installerOpened ? '继续安装' : '立即更新' }}
      </button>
      <button v-else class="btn primary wide" :disabled="checking" @click="checkUpdate(true)">
        重新检查
      </button>
    </div>
  </dialog>
</template>
<style scoped>
.update-dialog progress {
  width: 100%;
  accent-color: var(--accent);
}
.update-dialog .source {
  border-top: 1px solid var(--line);
  margin: 12px 0;
}
.update-dialog .source summary {
  font-size: 14px;
}
.update-dialog .sub {
  overflow-wrap: anywhere;
}
</style>
