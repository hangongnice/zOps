<script setup lang="ts">
import '@/styles/pages/diagnose-header.css'
import PageMark from "@/ridge/PageMark.vue"
import { computed, ref } from 'vue'
import SessionHistoryTrigger from '@/components/SessionHistoryTrigger.vue'
import OperationGuide from '@/components/panel/OperationGuide.vue'
import WorkspacePicker from '@/components/WorkspacePicker.vue'
import { useAnchoredDialog, panelStyleOf } from '@/composables/useAnchoredDialog'

const exportAnchor = ref<HTMLElement | null>(null)
const exportPanel = ref<HTMLElement | null>(null)
const { open: exportOpen, toggle: toggleExport, position: exportPosition } = useAnchoredDialog(exportAnchor, exportPanel)
const exportStyle = computed(() => panelStyleOf(exportPosition))

function onExport(kind: 'summary' | 'full') {
  exportOpen.value = false
  emit('export', kind)
}

defineProps<{
  llmHasKey: boolean
  hasReport: boolean
  hasMessages: boolean
  hasMaterial?: boolean
  sessionLoading: boolean
  /** 当前工作区；null 表示未分组 */
  workspaceId: number | null
}>()

const emit = defineEmits<{
  (e: 'settings'): void
  (e: 'export', kind: 'summary' | 'full'): void
  (e: 'new-chat'): void
  (e: 'update:workspaceId', v: number | null): void
  (e: 'open-attachments'): void
}>()

</script>

<template>
  <header class="topbar diagnose-topbar">
    <div class="tb-left">
      <component :is="hasMaterial || hasMessages ? 'strong' : 'h1'" class="page-name"><PageMark/>运维助手</component>
      <span class="tb-divider" aria-hidden="true"></span>
      <div class="tb-host"><slot name="target" /></div>
      <div class="group-picker">
        <WorkspacePicker
          :model-value="workspaceId"
          @update:model-value="(v) => emit('update:workspaceId', v)"
        />
      </div>
    </div>
    <div class="tb-right">
      <slot name="rail-toggle"/>
      <OperationGuide page="diagnose" title="运维助手" />
      <div class="session-tools" role="group" aria-label="会话工具">
        <slot name="records" />
        <SessionHistoryTrigger class="diagnose-history-trigger" />
      </div>

      <div ref="exportAnchor" class="export-entry">
        <button
          class="topbar-action tb-btn"
          :class="{ active: exportOpen }"
          title="更多会话操作" aria-label="更多会话操作"
          aria-haspopup="menu"
          :aria-expanded="exportOpen"
          type="button"
          @click="toggleExport"
        >
          <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><circle cx="5" cy="12" r="1.6"/><circle cx="12" cy="12" r="1.6"/><circle cx="19" cy="12" r="1.6"/></svg>
        </button>
        <Teleport to="body">
        <div v-if="exportOpen" ref="exportPanel" class="export-menu" role="menu" aria-label="会话操作" :style="exportStyle">
          <button class="em-item" role="menuitem" @click="exportOpen = false; emit('open-attachments')">附件库</button>
          <button v-if="!llmHasKey" class="em-item" role="menuitem" @click="exportOpen = false; emit('settings')">配置模型</button>
          <button
            v-if="hasMessages || hasReport" class="em-item" role="menuitem"
            :disabled="!hasReport"
            title="一页纸：结论、证据、修复与复查，适合现场展示"
            @click="onExport('summary')"
          >
            导出摘要<span class="em-hint">结论 · 证据 · 修复</span>
          </button>
          <button
            v-if="hasMessages || hasReport" class="em-item" role="menuitem"
            :disabled="!hasMessages"
            title="包含命令和脱敏输出预览；输出可能已截断，并非完整原始记录"
            @click="onExport('full')"
          >
            导出记录<span class="em-hint">命令 + 脱敏输出</span>
          </button>
        </div>
        </Teleport>
      </div>
    </div>
    <div class="tb-primary">
      <button type="button" class="topbar-action tb-btn start-session" aria-label="新建会话" title="新建会话" :disabled="sessionLoading" @click="emit('new-chat')"><svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.7" aria-hidden="true"><path d="M12 4H5a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h13a2 2 0 0 0 2-2v-7M15 3l6 6M10 14l3-1 9-9-2-2-9 9-1 3z"/></svg><span class="start-label">新建会话</span></button>
    </div>
  </header>
</template>

<style scoped>
.topbar {
  flex: none; display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px; min-height: 48px;
  box-sizing: border-box; padding: 6px clamp(12px, 2vw, 24px); border-bottom: 1px solid var(--card-border); background: var(--bg-card);
}
.tb-left, .tb-right, .tb-primary, .session-tools, .tb-host { display: flex; align-items: center; min-width: 0; gap: 6px; }
.tb-left { flex: 1; gap: 10px; }
.page-name { font-size: 16px; font-weight: 600; color: var(--text); white-space: nowrap; }
.tb-divider { width: 1px; height: 15px; background: var(--border); flex: none; }
.group-picker :deep(.ws-trigger) {
  display: inline-flex; align-items: center; justify-content: center; gap: 6px; height: 32px; min-height: 32px;
  padding: 0 9px; border: 1px solid transparent; border-radius: var(--r-sm); background: transparent; color: var(--text-muted); font: inherit; font-size: var(--fs-sm); cursor: pointer; white-space: nowrap;
  transition: background var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}
.export-entry > .tb-btn { width: 32px; height: 32px; min-height: 32px; padding: 0; border-radius: var(--r-sm); }
.group-picker :deep(.ws-trigger:hover) { background: var(--bg-hover); border-color: var(--border); color: var(--text); }
.tb-btn.start-session {
  height: 32px; min-height: 32px; border-radius: var(--r-sm); background: var(--brand-solid); color: var(--brand-on);
  font-size: var(--fs-sm); font-weight: 500; padding: 0 12px;
  transition: background var(--dur-fast) var(--ease-out);
}
.tb-btn.start-session:hover:not(:disabled) { background: var(--brand-solid-hover); }
.tb-primary { gap: 8px; }
.topbar :focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.export-menu {
  position: fixed;
  z-index: 1200;
  box-sizing: border-box;
  min-width: 220px;
  padding: 6px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-lift);
}

.em-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 9px 12px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-xs);
  white-space: nowrap;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out);
}

.em-item:hover:not(:disabled) {
  background: var(--bg-hover);
}

.em-item:disabled {
  opacity: 0.45;
  cursor: default;
}

.em-hint {
  flex: none;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
}

@container (min-width:811px) and (max-width:930px) {
  .tb-left { min-width:0; }
  .tb-host :deep(.host-tag){padding-inline:4px;gap:4px}
  .group-picker :deep(.ws-name){max-width:64px}
}
@container (max-width: 810px) {
  .topbar { display: grid; grid-template-columns: 1fr auto; gap: 2px 6px; padding: 6px 12px; }
  .tb-left { grid-column: 1 / -1; gap: 8px; flex-wrap: wrap; }
  .tb-right { justify-self: start; }
  .tb-primary { justify-self: end; }
  .group-picker { margin-left: auto; }
  .group-picker :deep(.ws-name) { max-width: 68px; }
}
</style>
