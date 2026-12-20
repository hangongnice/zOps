<script setup lang="ts">
import MotionSettings from '@/ridge/MotionSettings.vue'
import ThemePicker from '@/components/ThemePicker.vue'
import { useTheme } from '@/composables/useTheme'

const { currentTheme, setTheme, saved } = useTheme()
</script>

<template>
  <section data-settings-category="appearance" class="sk-card setting-card">
    <div class="card-head"><h3>外观</h3></div>
    <h4>界面皮肤</h4>
    <ThemePicker skin-picker expanded />
    <div class="theme-row">
      <span class="theme-row-label">主题颜色</span>
      <div class="theme-seg" role="group" aria-label="主题颜色">
        <button type="button" :aria-pressed="currentTheme === 'sunny'" :class="{ on: currentTheme === 'sunny' }" @click="setTheme('sunny',$event)">浅色</button>
        <button type="button" :aria-pressed="currentTheme === 'night'" :class="{ on: currentTheme === 'night' }" @click="setTheme('night',$event)">深色</button>
      </div>
    </div>
    <p class="theme-hint" role="status">{{ saved ? '每款皮肤单独记住深浅色。首次使用时，棱镜跟随系统，潮汐默认浅色。' : '浏览器无法保存偏好，本次选择仅在当前页面有效。' }}</p>
    <MotionSettings />
    <p class="theme-hint">
      <a href="fonts/misans/MiSans-License.pdf" target="_blank" rel="noopener">MiSans 字体许可协议</a>
    </p>
  </section>
</template>

<style scoped>
h4 { margin: 0 0 12px; font-size: 14px; font-weight: 550; }
.theme-grid { margin-bottom: 18px; }
.theme-row {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 6px 0 12px;
}
.theme-row-label {
  width: 108px;
  flex: 0 1 108px;
  font-size: 14px;
  color: var(--text-muted);
}
.theme-seg { display: inline-flex; flex:none; }
.theme-seg button {
  height: 34px;
  padding: 0 18px;
  border: 1px solid var(--border-strong);
  margin-left: -1px;
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: 14px;
  cursor: pointer;
}
.theme-seg button:first-child { margin-left: 0; border-radius: 4px 0 0 4px; }
.theme-seg button:last-child { border-radius: 0 4px 4px 0; }
.theme-seg button.on {
  position: relative;
  z-index: 1;
  background: var(--accent);
  border-color: var(--accent);
  color: var(--bg-card);
}
.theme-hint {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--text-faint);
  line-height: 1.6;
}
.theme-hint a { color: var(--accent); }
</style>
