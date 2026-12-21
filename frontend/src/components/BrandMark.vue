<script setup lang="ts">
import { useId } from 'vue'

withDefaults(defineProps<{ size?: number }>(), { size: 38 })

const uid = useId().replace(/[^a-zA-Z0-9_-]/g, '')
</script>

<template>
  <svg
    class="brand-mark"
    :width="size"
    :height="size"
    viewBox="0 0 48 48"
    role="img"
    aria-label="AAALife 拾光集"
  >
    <defs>
      <linearGradient :id="`bm-bg-${uid}`" x1="0" y1="0" x2="1" y2="1">
        <stop offset="0" stop-color="#de8159" />
        <stop offset="1" stop-color="#b44c2f" />
      </linearGradient>
      <clipPath :id="`bm-clip-${uid}`">
        <rect width="48" height="48" rx="14.5" />
      </clipPath>
    </defs>
    <g :clip-path="`url(#bm-clip-${uid})`">
      <rect width="48" height="48" :fill="`url(#bm-bg-${uid})`" />
      <circle cx="32.5" cy="17" r="7.4" fill="#ffebcf" />
      <circle
        cx="32.5"
        cy="17"
        r="11"
        fill="none"
        stroke="#ffebcf"
        stroke-opacity="0.35"
        stroke-width="1.3"
      />
      <path
        d="M-3 38 C7.5 27 16.5 28.5 24 34 C31.5 25.5 39 25 52 34.5 L52 52 L-3 52 Z"
        fill="#fff3e3"
      />
      <path
        d="M-3 42 C10.5 35 19.5 36.5 27 40 C35 35 42 35 52 40.5 L52 52 L-3 52 Z"
        fill="#f7dac4"
        opacity="0.85"
      />
      <path
        d="M10.5 18.5 l1.9 3.9 4.3.6 -3.1 3 .7 4.3 -3.8 -2 -3.8 2 .7 -4.3 -3.1 -3 4.3 -.6 Z"
        fill="#fff7ea"
        opacity="0.95"
      />
    </g>
  </svg>
</template>

<style scoped>
.brand-mark {
  flex: none;
  filter: drop-shadow(0 6px 12px rgba(169, 74, 46, 0.24));
}
</style>
