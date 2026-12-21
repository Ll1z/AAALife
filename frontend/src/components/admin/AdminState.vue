<script setup lang="ts">
import { computed } from 'vue'
import type { Component } from 'vue'
import { Collection, Search, Warning } from '@element-plus/icons-vue'

/**
 * 管理台深色空态 / 筛选无结果 / 错误态。
 * 与用户前台 EmptyState 的暖纸插画区分，使用墨色 + 暖金线环与图标。
 */
const props = withDefaults(
  defineProps<{
    variant?: 'empty' | 'error' | 'filter'
    title: string
    description?: string
    compact?: boolean
  }>(),
  { variant: 'empty', description: '', compact: false },
)

const icon = computed<Component>(() => {
  if (props.variant === 'error') return Warning
  if (props.variant === 'filter') return Search
  return Collection
})
</script>

<template>
  <div class="adms" :class="[`is-${variant}`, { 'is-compact': compact }]" role="status">
    <div class="adms__art" aria-hidden="true">
      <span class="adms__ring adms__ring--outer"></span>
      <span class="adms__ring adms__ring--inner"></span>
      <span class="adms__icon">
        <el-icon><component :is="icon" /></el-icon>
      </span>
      <span class="adms__star adms__star--a"></span>
      <span class="adms__star adms__star--b"></span>
    </div>
    <p class="adms__eyebrow">
      {{ variant === 'error' ? 'REQUEST FAILED' : variant === 'filter' ? 'NO MATCHES' : 'EMPTY ARCHIVE' }}
    </p>
    <h3 class="adms__title">{{ title }}</h3>
    <p v-if="description" class="adms__desc">{{ description }}</p>
    <div v-if="$slots.default" class="adms__actions">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.adms {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 46px 22px 50px;
  text-align: center;
}

.adms.is-compact {
  padding: 28px 16px 30px;
}

.adms__art {
  position: relative;
  display: grid;
  place-items: center;
  width: 96px;
  height: 96px;
  margin-bottom: 16px;
}

.adms__ring {
  position: absolute;
  border-radius: 50%;
  border: 1px solid var(--adm-border-strong);
}

.adms__ring--outer {
  inset: 0;
  border-style: dashed;
  opacity: 0.7;
  animation: adms-rotate 26s linear infinite;
}

.adms__ring--inner {
  inset: 15px;
  background: radial-gradient(circle at 35% 30%, rgba(216, 173, 106, 0.18), rgba(216, 173, 106, 0.02) 70%);
  border-color: rgba(216, 173, 106, 0.38);
}

.adms.is-error .adms__ring--inner {
  background: radial-gradient(circle at 35% 30%, rgba(221, 151, 139, 0.2), rgba(221, 151, 139, 0.02) 70%);
  border-color: rgba(221, 151, 139, 0.42);
}

.adms__icon {
  position: relative;
  z-index: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 46px;
  height: 46px;
  border-radius: 14px;
  background: linear-gradient(145deg, rgba(216, 173, 106, 0.22), rgba(216, 173, 106, 0.04));
  border: 1px solid rgba(216, 173, 106, 0.36);
  color: var(--adm-gold-strong);
  font-size: 21px;
  box-shadow: 0 14px 28px -18px rgba(0, 0, 0, 0.9);
}

.adms.is-error .adms__icon {
  background: linear-gradient(145deg, rgba(221, 151, 139, 0.24), rgba(221, 151, 139, 0.04));
  border-color: rgba(221, 151, 139, 0.4);
  color: #efb2a6;
}

.adms__star {
  position: absolute;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--adm-gold);
  opacity: 0.7;
}

.adms__star--a {
  top: 7px;
  right: 10px;
}

.adms__star--b {
  bottom: 9px;
  left: 8px;
  width: 3px;
  height: 3px;
  opacity: 0.45;
}

.adms__eyebrow {
  font-family: var(--font-mono);
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.22em;
  color: var(--adm-muted-light);
}

.adms__title {
  margin-top: 7px;
  font-family: var(--font-display);
  font-size: 19px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--adm-text);
}

.adms__desc {
  margin-top: 7px;
  max-width: 460px;
  font-size: 12px;
  line-height: 1.8;
  color: var(--adm-muted);
  white-space: pre-line;
  overflow-wrap: anywhere;
}

.adms__actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 16px;
}

@keyframes adms-rotate {
  to {
    transform: rotate(360deg);
  }
}

@media (prefers-reduced-motion: reduce) {
  .adms__ring--outer {
    animation: none;
  }
}
</style>
