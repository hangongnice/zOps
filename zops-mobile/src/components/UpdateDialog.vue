<script setup lang="ts">
import { computed, ref, watch, onMounted, onBeforeUnmount } from 'vue'
import I from './I.vue'
import {
  latest,
  updateOpen,
  checking,
  downloading,
  progress,
  updateError,
  installerOpened,
  retryInstall,
  releaseHistory,
  origin,
  custom,
  installedVersion,
  checkUpdate,
  installUpdate,
  sourceChange
} from '../lib/updates'
const dialog = ref<HTMLDialogElement>()
const body = ref<HTMLDivElement>()
const field = ref(custom.value)
const sourceError = ref('')
const edited = computed(() => field.value !== custom.value)
function saveSource() {
  sourceError.value = sourceChange(field.value)
  if (!sourceError.value) field.value = custom.value
}
function revertSource() {
  field.value = custom.value
  if (!latest.value) void checkUpdate(true)
  sourceError.value = ''
}
watch([checking, downloading], () => body.value?.scrollTo(0, 0))
onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => dialog.value?.close())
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
    <div ref="body" class="update-body">
      <div class="sub">
        已安装 {{ installedVersion }}
        <span v-if="latest?.bytes"> · 更新包 {{ (latest.bytes / 1048576).toFixed(2) }} MB</span>
      </div>
      <p v-if="checking" role="status">正在检查更新…</p>
      <template v-else-if="latest?.available">
        <p class="wrap">{{ latest.notes }}</p>
        <p v-if="latest.resumeBytes && !retryInstall && !downloading && !installerOpened" class="sub">
          已下载 {{ (latest.resumeBytes / 1048576).toFixed(2) }} MB，服务器不支持续传时将重新下载。
        </p>
        <template v-if="downloading"
          ><progress aria-label="更新下载进度" :value="progress" max="100" />
          <div role="status">
            {{ progress === 100 ? '正在校验安装包…' : '正在下载 ' + progress + '%' }}
          </div></template
        >
        <p v-else class="sub">
          {{
            installerOpened
              ? '已打开系统安装界面。若取消安装，可以继续安装。'
              : '安装将重启应用，本次登录的临时草稿不会保留。请先另存必要内容并结束终端会话。首次更新时，系统可能要求允许 zOps 安装应用。'
          }}
        </p>
      </template>
      <p v-else-if="latest" class="green">已是最新版本</p>
      <p v-if="updateError && !edited" role="alert" class="chip bad">{{ updateError }}</p>
      <details v-if="!downloading" class="source">
        <summary>最近更新记录</summary>
        <div v-for="entry in releaseHistory" :key="entry.version" class="release">
          <strong>{{ entry.version }}</strong>
          <p class="sub">{{ entry.notes }}</p>
        </div>
      </details>
      <details v-if="!downloading" class="source">
        <summary>更新来源</summary>
        <p class="sub">当前来源 {{ origin || '尚未设置' }} · 留空可恢复默认来源</p>
        <label
          >自定义更新服务地址<input
            type="url"
            aria-label="更新服务地址"
            v-model="field"
            @input="sourceError = ''"
            autocapitalize="off"
            placeholder="https://ops.example.com"
            :disabled="checking"
        /></label>
      </details>
    </div>
    <div v-if="edited" class="source-edit">
      <p v-if="sourceError" role="alert" class="chip bad">来源未保存。{{ sourceError }}</p>
      <p v-else class="sub" role="status">更新来源尚未保存，关闭将放弃修改。</p>
      <div class="actions">
        <button class="btn" @click="revertSource">撤销修改</button>
        <button class="btn primary wide" :disabled="checking" @click="saveSource">保存并检查</button>
      </div>
    </div>
    <div v-else class="actions">
      <button class="btn" :disabled="downloading" @click="close">
        {{ latest?.available ? '稍后' : '关闭' }}
      </button>
      <button
        v-if="latest?.available"
        class="btn primary wide"
        :disabled="downloading"
        @click="installUpdate"
      >
        {{ downloading ? '准备安装…' : installerOpened ? '继续安装' : retryInstall ? '重试更新' :
          latest.resumeBytes ? '继续下载' : '立即更新' }}
      </button>
      <button v-else class="btn primary wide" :disabled="checking" @click="checkUpdate(true)">
        重新检查
      </button>
    </div>
  </dialog>
</template>
<style scoped>
.update-dialog[open] {
  display: flex;
  flex-direction: column;
  max-height: 90vh;
  max-height: 90dvh;
  padding-top: 12px;
  overflow: hidden;
}
.update-dialog > :not(.update-body) { flex: none; }
.update-dialog h2 { font-size: 18px; }
.update-body { overflow: auto; overscroll-behavior: contain; }
.update-body p { max-height: none; margin: 10px 0; overflow: visible; }
.update-dialog > .actions, .source-edit { padding-top: 12px; border-top: 1px solid var(--line); }
.source-edit p { margin: 0 0 10px; }
.update-dialog progress {
  width: 100%;
  accent-color: var(--accent);
}
.update-dialog .source {
  border-top: 1px solid var(--line);
  margin-top: 6px;
}
.update-dialog .source summary {
  min-height: 44px;
  font-size: 14px;
}
.update-dialog .release {
  margin: 6px 0 12px;
}
.update-dialog .release p {
  margin: 3px 0;
}
.update-dialog .sub {
  overflow-wrap: anywhere;
}
</style>
