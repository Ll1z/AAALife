<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { getInitials, hashString } from '@/utils/format'

const props = withDefaults(
  defineProps<{
    src?: string | null
    name?: string | null
    size?: number
    /** 纯装饰场景（旁边已有名字）可设为 true，读屏会忽略 */
    decorative?: boolean
  }>(),
  { src: null, name: '', size: 44, decorative: false },
)

const failed = ref(false)

watch(
  () => props.src,
  () => {
    failed.value = false
  },
)

const showImage = computed(() => Boolean(props.src) && !failed.value)
const initials = computed(() => getInitials(props.name))
const fallbackStyle = computed(() => {
  // 暖色系文字头像：按名字稳定选色
  const palettes = [
    ['#e9c9ae', '#cf8f6e', '#6a3a26'],
    ['#d5dfc8', '#93aa86', '#3f5439'],
    ['#f0d1cc', '#d19693', '#6a3b3e'],
    ['#e8d9bd', '#c7a56c', '#5f4826'],
    ['#d5e2e3', '#8fb3b7', '#35545b'],
    ['#e5d5dc', '#b792a3', '#5a3d4b'],
  ]
  const palette = palettes[hashString(props.name || 'aaalife') % palettes.length]
  return {
    background: `linear-gradient(140deg, ${palette[0]} 0%, ${palette[1]} 100%)`,
    color: palette[2],
  }
})
</script>

<template>
  <span
    class="user-avatar"
    :class="{ 'is-fallback': !showImage }"
    :style="{ width: `${size}px`, height: `${size}px`, fontSize: `${Math.max(11, Math.round(size * 0.36))}px` }"
    :aria-hidden="decorative ? 'true' : undefined"
  >
    <img
      v-if="showImage"
      :src="src || undefined"
      :alt="decorative ? '' : `${name || '用户'} 的头像`"
      loading="lazy"
      decoding="async"
      @error="failed = true"
    />
    <span v-else class="user-avatar__fallback" :style="fallbackStyle" aria-hidden="true">
      {{ initials }}
    </span>
  </span>
</template>

<style scoped>
.user-avatar {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  border-radius: 50%;
  overflow: hidden;
  background: var(--paper-deep);
  box-shadow: inset 0 0 0 1px rgba(74, 54, 38, 0.08);
  vertical-align: middle;
  line-height: 1;
  user-select: none;
}

.user-avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.user-avatar__fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  font-family: var(--font-display);
  font-weight: 700;
  letter-spacing: 0.02em;
  line-height: 1;
}
</style>
