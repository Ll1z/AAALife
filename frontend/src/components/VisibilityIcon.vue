<script setup lang="ts">
import type { Visibility } from '@/types/api'

withDefaults(defineProps<{ type: Visibility; size?: number }>(), { size: 15 })
</script>

<template>
  <svg
    class="visibility-icon"
    :width="size"
    :height="size"
    viewBox="0 0 20 20"
    fill="none"
    stroke="currentColor"
    stroke-width="1.55"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <!-- 公开：地球 -->
    <template v-if="type === 'PUBLIC'">
      <circle cx="10" cy="10" r="7.4" />
      <ellipse cx="10" cy="10" rx="3.2" ry="7.4" />
      <path d="M2.9 10h14.2M4.3 6.1h11.4M4.3 13.9h11.4" />
    </template>

    <!-- 仅好友：两个人 -->
    <template v-else-if="type === 'FRIENDS'">
      <circle cx="7.4" cy="7.3" r="2.7" />
      <path d="M2.6 16.2c0-2.6 2.1-4.5 4.8-4.5s4.8 1.9 4.8 4.5" />
      <path d="M13.1 5.1a2.5 2.5 0 0 1 0 4.7" />
      <path d="M14.5 11.9c1.8.4 3 1.9 3 4.3" />
    </template>

    <!-- 仅自己：锁 -->
    <template v-else>
      <rect x="4.2" y="9" width="11.6" height="8.2" rx="2.4" />
      <path d="M6.7 9V6.5a3.3 3.3 0 0 1 6.6 0V9" />
      <circle cx="10" cy="12.8" r="1.2" fill="currentColor" stroke="none" />
      <path d="M10 13.7v1.4" />
    </template>
  </svg>
</template>

<style scoped>
.visibility-icon {
  flex: none;
  display: inline-block;
  vertical-align: middle;
}
</style>
