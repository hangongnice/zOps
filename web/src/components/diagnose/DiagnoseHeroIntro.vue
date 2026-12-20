<script setup lang="ts">
import RIcon from '@/ridge/RIcon.vue'
import SignalArt from '@/ridge/SignalArt.vue'

defineProps<{
  hasTarget: boolean
  hasHosts: boolean
  loading: boolean
  loadError: string
  deploy: boolean
}>()

defineEmits<{
  (e: 'add-host'): void
  (e: 'pick-target'): void
  (e: 'retry'): void
}>()
</script>

<template>
  <section v-if="hasTarget && !loadError && !loading" class="context-strip" :class="{deploy}" aria-label="当前操作模式">
    <SignalArt />
    <span><RIcon :name="deploy ? 'shield-alert' : 'shield-check'" :size="18"/>{{ deploy ? '授权部署模式' : '只读排查模式' }}</span>
    <p>{{ deploy ? '执行需遵循主机权限和审批策略' : '需要变更时，请先切换到部署模式' }}</p>
  </section>
  <section v-else class="intro" aria-labelledby="diagnose-intro-title">
    <div class="intro-copy">
      <div class="intro-head">
        <h2 id="diagnose-intro-title">选择目标主机</h2>
        <span class="intro-mode" :class="{ 'is-deploy': deploy }">
          {{ deploy ? '授权部署模式' : '只读排查模式' }}
        </span>
      </div>
      <p v-if="loading" role="status">正在加载主机列表…</p>
      <div v-else-if="loadError" class="intro-action" role="alert">
        <span>加载主机失败：{{ loadError }}</span>
        <button type="button" class="sk-btn sk-btn-sm" @click="$emit('retry')">重试</button>
      </div>
      <div v-else-if="!hasTarget" class="intro-action">
        <span>{{ hasHosts ? '选择本次任务要操作的主机。' : '添加一台主机后即可发起运维任务。' }}</span>
        <button type="button" class="sk-btn sk-btn-primary sk-btn-sm" @click="hasHosts ? $emit('pick-target') : $emit('add-host')">
          {{ hasHosts ? '选择目标主机' : '添加主机' }} <span aria-hidden="true">→</span>
        </button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.context-strip{display:flex;position:relative;align-items:center;gap:12px;min-height:60px;padding:12px 16px;overflow:hidden;background:var(--bg-subtle);border-radius:12px;isolation:isolate}
.context-strip .signal-art{position:absolute;width:clamp(88px,28%,340px);height:100%;right:0;top:0;pointer-events:none;mask-image:linear-gradient(90deg,transparent,#000 60%);z-index:-1}
.context-strip span{display:flex;align-items:center;gap:8px;color:var(--text);font-weight:580;font-size:14px;white-space:nowrap}
.context-strip span .rz-i{color:var(--accent)}
.context-strip.deploy span .rz-i{color:var(--rz-orange)}
.context-strip p{font-size:13px;color:var(--text-muted);line-height:1.6;margin:0}
.intro h2{font-size:18px;margin:0;color:var(--text)}
@container (max-width:680px){.context-strip .signal-art{opacity:.45;width:21%}}
@media(max-width:610px){.context-strip{display:grid;gap:3px;padding:12px}.context-strip p{font-size:12px}.context-strip .signal-art{width:34%}}

.intro {
  position: relative;
  display: flex;
  align-items: center;
  box-sizing: border-box;
  padding: 20px 24px;
  border: 1px solid var(--card-border);
  border-inline-start: 3px solid var(--accent);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
}

.intro-copy {
  width: 100%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.intro-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
}

.intro-mode {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent);
  font-size: var(--fs-2xs);
  font-weight: 500;
}

.intro-mode.is-deploy {
  border-color: var(--warn-border);
  background: var(--warn-soft);
  color: var(--warn-text, var(--warn));
}

.intro p,
.intro-action {
  margin: 0;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.intro-action {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 12px;
}

@container (max-width: 600px) {
  .intro {
    padding: 16px 18px;
  }
}
</style>

