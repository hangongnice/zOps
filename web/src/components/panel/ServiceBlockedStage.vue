<script setup lang="ts">
import '@/styles/pages/panel.css'
import RIcon from '@/ridge/RIcon.vue' 
/**
 * 托管服务未就绪 / 未安装阻断态：
 * 虚化列表骨架 + 居中白色浮层卡片，统一 Nginx、Caddy 等服务缺失时的引导闭环。
 */
withDefaults(
  defineProps<{
    title: string
    message?: string
    tips?: string[]
    actionText?: string
    retryText?: string
    manualHint?: string
    loading?: boolean
    columns: string[]
    primaryGhostLabel?: string
    secondaryGhostLabel?: string
    searchPlaceholder?: string
  }>(),
  {
    message: '',
    tips: () => [],
    actionText: '',
    retryText: '重新检测',
    manualHint: '',
    loading: false,
    primaryGhostLabel: '创建',
    secondaryGhostLabel: '筛选',
    searchPlaceholder: '搜索名称 / 域名 / 上游',
  },
)

const emit = defineEmits<{
  action: []
  retry: []
}>()
</script>

<template>
  <div class="svc-blocked-stage">
    <div class="svc-blocked-backdrop" aria-hidden="true">
      <div class="svc-ghost-bar">
        <div class="svc-ghost-bar-left">
          <span class="svc-ghost-btn is-primary">{{ primaryGhostLabel }}</span>
          <span v-if="secondaryGhostLabel" class="svc-ghost-btn">{{ secondaryGhostLabel }}</span>
        </div>
        <span class="svc-ghost-input">{{ searchPlaceholder }}</span>
      </div>
      <div
        class="svc-ghost-thead"
        :style="{ gridTemplateColumns: `repeat(${Math.max(columns.length, 1)}, minmax(0, 1fr))` }"
      >
        <span v-for="col in columns" :key="col">{{ col }}</span>
      </div>
      <div class="svc-ghost-empty">暂无数据</div>
      <div class="svc-ghost-foot">共 0 条</div>
    </div>

    <div class="svc-blocked-float" role="status">
      <span class="state-glyph"><RIcon :name="loading?'refresh-cw':'server-off'" :size="23"/></span>
      <p class="svc-float-title">{{ title }}</p>
      <p v-if="message" class="svc-float-msg">{{ message }}</p>
      <div class="svc-float-acts">
        <template v-if="actionText">
          <button type="button" class="svc-float-link" @click="emit('action')">
            <svg
              viewBox="0 0 24 24"
              width="15"
              height="15"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
              aria-hidden="true"
            >
              <path d="M10 14 21 3" />
              <path d="M15 3h6v6" />
              <path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6" />
            </svg>
            <span>{{ actionText }}</span>
          </button>
          <span class="svc-float-sep" aria-hidden="true">|</span>
          <button type="button" class="svc-float-refresh" :disabled="loading" @click="emit('retry')">
            {{ retryText }}
          </button>
        </template>
        <button v-else type="button" class="svc-float-link" :disabled="loading" @click="emit('retry')">
          {{ retryText }}
        </button>
      </div>
      <div v-if="$slots.extra" class="svc-float-extra">
        <slot name="extra" />
      </div>
      <ul v-if="tips.length" class="svc-float-tips">
        <li v-for="tip in tips" :key="tip">{{ tip }}</li>
      </ul>
      <p v-if="manualHint" class="svc-float-hint">{{ manualHint }}</p>
    </div>
  </div>
</template>

<style scoped>
.svc-blocked-stage {
  position: relative;
  min-height: 360px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}
.svc-blocked-backdrop {
  display: flex;
  flex-direction: column;
  min-height: 360px;
  opacity: 0.42;
  filter: blur(0.4px);
  pointer-events: none;
  user-select: none;
}
.svc-ghost-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 20px;
  border-bottom: 1px solid var(--border);
}
.svc-ghost-bar-left {
  display: flex;
  align-items: center;
  gap: 8px;
}
.svc-ghost-btn {
  display: inline-flex;
  align-items: center;
  height: 30px;
  padding: 0 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-card);
  color: var(--text-muted);
  font-size: var(--fs-xs);
}
.svc-ghost-btn.is-primary {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}
.svc-ghost-input {
  display: inline-flex;
  align-items: center;
  width: 220px;
  max-width: 45%;
  height: 30px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.svc-ghost-thead {
  display: grid;
  gap: 12px;
  padding: 11px 20px;
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border);
  color: var(--text-faint);
  font-size: var(--fs-xs);
  font-weight: 500;
}
.svc-ghost-empty {
  flex: 1;
  display: grid;
  place-items: center;
  min-height: 200px;
  color: var(--text-faint);
  font-size: var(--fs-sm);
}
.svc-ghost-foot {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding: 11px 20px;
  border-top: 1px solid var(--border);
  color: var(--text-faint);
  font-size: var(--fs-2xs);
}
.svc-blocked-float {
  position: absolute;
  top: 52%;
  left: 50%;
  transform: translate(-50%, -50%);
  width: min(520px, calc(100% - 32px));
  padding: 24px 32px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-lift);
  text-align: center;
  box-sizing: border-box;
}
.svc-float-title {
  margin: 0;
  color: var(--text);
  font-size: var(--fs-base);
  font-weight: 500;
  line-height: 1.6;
}
.svc-float-msg {
  margin: 6px 0 0;
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.svc-float-acts {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  margin-top: 10px;
  flex-wrap: wrap;
}
.svc-float-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 8px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--accent);
  font: inherit;
  font-size: var(--fs-sm);
  font-weight: 500;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}
.svc-float-link:hover:not(:disabled) {
  background: var(--accent-soft);
  color: var(--accent-hover);
}
.svc-float-sep {
  color: var(--border-strong);
  font-size: var(--fs-2xs);
}
.svc-float-refresh {
  padding: 4px 8px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-sm);
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}
.svc-float-refresh:hover:not(:disabled) {
  background: var(--bg-hover);
  color: var(--text);
}
.svc-float-extra {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--border);
}
.svc-float-tips {
  margin: 12px 0 0;
  padding: 10px 14px 10px 26px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  text-align: left;
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  line-height: 1.6;
}
.svc-float-tips li + li {
  margin-top: 4px;
}
.svc-float-hint {
  margin: 10px 0 0;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  line-height: 1.5;
  font-family: var(--font-mono);
}
</style>
