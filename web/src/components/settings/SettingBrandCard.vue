<script setup lang="ts">
import BrandMark from '@/components/BrandMark.vue'
import type { useSettingsBrand } from '@/composables/useSettingsBrand'

defineProps<{ brand: ReturnType<typeof useSettingsBrand> }>()
</script>

<template>
  <section data-settings-category="system" class="sk-card setting-card">
    <div class="card-head"><h3>品牌</h3></div>

    <div class="row">
      <label for="settingview-field-6">系统名称</label>
      <input id="settingview-field-6" v-model="brand.systemName" class="ipt" maxlength="40" />
    </div>

    <div class="row">
      <label for="settingview-field-7">短名称</label>
      <input id="settingview-field-7" v-model="brand.shortName" class="ipt" maxlength="20" placeholder="侧栏 Logo 位置" />
    </div>

    <div class="row">
      <label>图标</label>
      <div class="picker">
        <div class="logo-preview">
          <div class="lp-box">
            <img v-if="brand.isImageLogo && brand.logoUrl" :src="brand.logoUrl" :alt="brand.shortName || '智维'" class="lp-img" />
            <BrandMark v-else-if="!brand.logoEmoji" :size="40" />
            <span v-else class="lp-emoji">{{ brand.logoEmoji }}</span>
          </div>
          <div class="lp-info">
            <div class="lp-type">
              {{ brand.isImageLogo ? '当前使用：图片' : (brand.logoEmoji ? '当前使用：图标字符' : '当前使用：内置 Logo') }}
            </div>
            <div class="lp-name">{{ brand.isImageLogo && brand.logoFileName ? brand.logoFileName : 'zOps · 智维' }}</div>
          </div>
        </div>

        <div class="opt-block">
          <div class="opt-label">图标样式</div>
          <div class="emoji-row">
            <button
              class="emoji-btn builtin"
              :class="{ on: !brand.logoEmoji && !brand.isImageLogo }"
              title="使用内置 Logo"
              aria-label="使用内置 Logo"
              @click="brand.useBuiltinLogo"
            >
              <BrandMark :size="30" />
            </button>
            <button
              v-for="e in brand.presetEmojis"
              :key="e"
              class="emoji-btn"
              :class="{ on: brand.logoEmoji === e && !brand.isImageLogo }"
              @click="brand.pickEmoji(e)"
            >
              {{ e }}
            </button>
          </div>
        </div>

        <div class="opt-block">
          <div class="opt-label">自定义图片</div>
          <div class="upload-row">
            <input
              :ref="brand.setFileInput"
              type="file"
              accept="image/png,image/jpeg,image/gif,image/webp,image/x-icon"
              class="hidden-file"
              @change="brand.onFilePicked"
            />
            <button class="btn-sm primary" :disabled="brand.uploading" @click="brand.pickFile">
              {{ brand.uploading ? '上传中…' : (brand.logoFileName ? '更换图片' : '上传图片') }}
            </button>
            <button
              v-if="brand.logoFileName"
              class="btn-sm"
              :disabled="brand.uploading || brand.isImageLogo"
              @click="brand.switchToImage"
            >
              使用图片
            </button>
            <button
              v-if="brand.logoFileName"
              class="btn-sm"
              :disabled="brand.uploading || !brand.isImageLogo"
              @click="brand.switchToEmoji"
            >
              改用图标
            </button>
            <button v-if="brand.uploading" class="btn-sm" @click="brand.cancelUpload">取消上传</button>
            <button
              v-if="brand.logoFileName"
              :disabled="brand.uploading"
              class="btn-sm danger"
              @click="brand.doClearLogo"
            >
              删除图片
            </button>
          </div>
          <p class="upload-hint">PNG / JPG / GIF / WebP / ICO，单文件不超过 8 MiB。</p>
        </div>
      </div>
    </div>
  </section>
</template>
