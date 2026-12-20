<script setup lang="ts">
import '@/styles/pages/panel.css'
/**
 * 内容卡片。
 *
 * <p>视觉语言只有三件事：
 *   1. 白底 + 1px 浅描边 + 6px 圆角 + 极淡投影；
 *   2. 标题 16px / 500 字重，**左侧 4×14px 主色竖条**，竖条与文字间距 13px；
 *   3. 标题与内容之间留 20px。
 *
 * <p>插槽对应关系：
 *   - `leading`      标题**左侧**的动作区（列表页的「创建 / 同步」放这里）
 *   - `title`        标题区（默认渲染 `title` 属性）
 *   - `actions`      标题右侧工具区
 *   - `prompt`       标题与内容之间的一条提示
 *   - 默认插槽       内容
 *
 * <p>`flush` 用于表格：内容撑满卡片，卡片不补左右内边距。
 * <p>`toolbar` 用于列表页：不画竖条标题，整条标题区就是一行工具（左动作、右筛选）。
 */
withDefaults(
  defineProps<{
    title?: string
    hint?: string
    flush?: boolean
    /** 内边距挡位：默认 20px，`tight` 收紧到 16px（详情类内容用） */
    tight?: boolean
    /** 标题区不画竖条标题，只留一条工具行（列表页内容卡的无标题形态） */
    toolbar?: boolean
  }>(),
  { flush: false, tight: false, toolbar: false },
)
</script>

<template>
  <section class="p-card" :class="{ 'is-flush': flush, 'is-tight': tight, 'is-toolbar': toolbar }">
    <div v-if="title || $slots.title || $slots.actions || $slots.leading" class="p-card-head">
      <div class="p-card-leading">
        <slot name="leading" />
      </div>
      <div class="p-card-title-wrap">
        <slot name="title">
          <h2 v-if="title" class="p-card-title">{{ title }}</h2>
        </slot>
        <span v-if="hint" class="p-card-hint">{{ hint }}</span>
      </div>
      <div v-if="$slots.actions" class="p-card-actions">
        <slot name="actions" />
      </div>
    </div>
    <div v-if="$slots.prompt" class="p-card-prompt">
      <slot name="prompt" />
    </div>
    <div class="p-card-body">
      <slot />
    </div>
  </section>
</template>

<style scoped>
.p-card {
  min-width: 0;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: 6px;
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

/* 标题行：两端对齐，gap 12px，不加下边框 —— 靠内容区的 20px 上间距分开 */
.p-card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 20px 20px 0;
}

.p-card-title-wrap {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  flex: 1;
}

/*
 * 工具行左侧的动作区：占据剩余空间，把 #actions 顶到最右。
 * 列表页的工具条就是这个形态 —— 左侧创建/同步，右侧视图切换/搜索/刷新。
 */
.p-card-leading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  flex: none;
  max-width: 100%;
}

.p-card-leading:empty {
  display: none;
}

/* 工具行形态：不画竖条标题，只留一条 20px 内边距的整齐工具行 */
.p-card.is-toolbar .p-card-head {
  padding: 14px 20px;
  border-bottom: 1px solid var(--border);
}

/* 工具行形态下不画竖条标题（内容卡顶部只保留一行工具条） */
.p-card.is-toolbar .p-card-title::before {
  display: none;
}

.p-card.is-toolbar .p-card-title {
  padding-left: 0;
  font-size: 14px;
  font-weight: 400;
  color: var(--text-muted);
}

/*
 * 标题左侧的竖条用 ::before 画在 padding 里，
 * 这样长标题换行时竖条仍然贴着第一行。
 */
.p-card-title {
  position: relative;
  margin: 0;
  padding-left: 13px;
  font-size: 16px;
  font-weight: 500;
  color: var(--text);
  line-height: 1.4;
  display: flex;
  align-items: center;
  min-width: 0;
  overflow-wrap: anywhere;
}

.p-card-title::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  width: 4px;
  height: 14px;
  margin-top: -7px;
  border-radius: 10px;
  background: var(--accent);
}

.p-card-hint {
  font-size: 12px;
  color: var(--text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.p-card-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  flex: none;
  max-width: 100%;
}

.p-card-prompt {
  padding: 10px 20px 0;
}

/* flush 卡片的内容撑满左右，但提示条仍然要留边距，
   并且与表格之间要有下间距 —— 否则文字会贴着表格第一行。 */
.p-card.is-flush .p-card-prompt {
  padding: 10px 20px 12px;
}

.p-card-body {
  padding: 20px;
}

.p-card.is-tight .p-card-body {
  padding: 16px;
}

.p-card.is-flush .p-card-body {
  padding: 0;
}
</style>
