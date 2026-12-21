<script setup lang="ts">
withDefaults(
  defineProps<{
    variant?: 'empty' | 'filter' | 'error' | 'not-found' | 'locked'
    title: string
    description?: string
    compact?: boolean
  }>(),
  { variant: 'empty', description: '', compact: false },
)
</script>

<template>
  <div class="empty-state" :class="[`is-${variant}`, { 'is-compact': compact }]" role="status">
    <div class="empty-state__art" aria-hidden="true">
      <svg viewBox="0 0 200 160" fill="none" xmlns="http://www.w3.org/2000/svg">
        <!-- 空态：一张等待被填满的拍立得 -->
        <template v-if="variant === 'empty'">
          <circle cx="100" cy="80" r="60" fill="#fbe9dd" opacity="0.78" />
          <ellipse cx="100" cy="143" rx="54" ry="6" fill="rgba(74,54,38,.08)" />
          <g transform="rotate(-6 100 78)">
            <rect x="60" y="34" width="84" height="94" rx="8" fill="#fffdf9" stroke="#dbc9b8" stroke-width="1.6" />
            <rect x="68" y="42" width="68" height="64" rx="4" fill="#f6cbaa" />
            <circle cx="116" cy="60" r="10" fill="#fff2d0" />
            <path d="M68 92 C 80 80 92 82 102 90 C 112 78 124 78 136 88 V106 H68 Z" fill="#cb7d5f" />
            <path d="M68 98 C 82 88 94 92 104 98 C 114 92 126 92 136 98 V106 H68 Z" fill="#8d5140" opacity="0.9" />
            <rect x="76" y="116" width="30" height="4" rx="2" fill="#e8dacb" />
            <rect x="112" y="116" width="16" height="4" rx="2" fill="#efe4d9" />
          </g>
          <rect x="86" y="24" width="35" height="12" rx="2" fill="#f1d8aa" opacity="0.92" transform="rotate(-8 100 30)" />
          <path d="M167 50 l2.4 5 5.4 .7 -4 3.8 1 5.3 -4.8 -2.6 -4.8 2.6 1 -5.3 -4 -3.8 5.4 -.7z" fill="#e0b276" />
          <circle cx="41" cy="96" r="3" fill="#e4b198" />
          <path d="M42 38 q 10 -8 20 0" stroke="#d9b69c" stroke-width="1.6" stroke-linecap="round" />
          <path d="M157 118 q 8 -6 16 0" stroke="#d9b69c" stroke-width="1.6" stroke-linecap="round" />
        </template>

        <!-- 筛选无结果：照片 + 放大镜 -->
        <template v-else-if="variant === 'filter'">
          <circle cx="100" cy="80" r="60" fill="#f1ebdd" opacity="0.85" />
          <ellipse cx="100" cy="143" rx="52" ry="6" fill="rgba(74,54,38,.08)" />
          <rect x="48" y="46" width="88" height="68" rx="11" fill="#fffdf9" stroke="#d8c6b4" stroke-width="1.6" />
          <rect x="58" y="56" width="68" height="40" rx="6" fill="#dce6d2" />
          <circle cx="109" cy="67" r="7" fill="#fff2ce" />
          <path d="M58 88 C 70 77 82 80 92 88 C 102 78 114 78 126 88 V96 H58 Z" fill="#8ba283" />
          <path d="M58 92 C 72 84 84 87 94 92 C 106 86 116 86 126 92 V96 H58 Z" fill="#627a5f" opacity="0.85" />
          <circle cx="130" cy="98" r="20" fill="#fffdf9" fill-opacity="0.92" stroke="#c65f3e" stroke-width="3" />
          <path d="M145 113 l13 14" stroke="#c65f3e" stroke-width="4" stroke-linecap="round" />
          <path d="M41 48 l2 4.2 4.5 .6 -3.3 3.2 .8 4.4 -4 -2.2 -4 2.2 .8 -4.4 -3.3 -3.2 4.5 -.6z" fill="#e0b276" />
        </template>

        <!-- 网络/加载错误：云朵与小雨 -->
        <template v-else-if="variant === 'error'">
          <circle cx="100" cy="80" r="60" fill="#f8e5e0" opacity="0.85" />
          <ellipse cx="100" cy="143" rx="52" ry="6" fill="rgba(74,54,38,.08)" />
          <circle cx="62" cy="58" r="18" fill="#f7d7ab" opacity="0.8" />
          <path
            d="M66 108 H140 C154 108 164 98 164 86 C164 73 154 64 141 63 C136 45 119 34 101 37 C82 40 70 54 69 72 C54 73 44 84 45 97 C46 104 54 108 66 108 Z"
            fill="#fffdf9"
            stroke="#d9c1b6"
            stroke-width="1.8"
            stroke-linejoin="round"
          />
          <path d="M82 118 l-4 9 M99 118 l-4 9 M116 118 l-4 9" stroke="#d08d7e" stroke-width="3" stroke-linecap="round" />
          <circle cx="100" cy="75" r="13" fill="#f9e3dd" />
          <path d="M100 68 v7" stroke="#b64a3c" stroke-width="2.6" stroke-linecap="round" />
          <circle cx="100" cy="81" r="1.6" fill="#b64a3c" />
          <path d="M160 46 l2 4.2 4.5 .6 -3.3 3.2 .8 4.4 -4 -2.2 -4 2.2 .8 -4.4 -3.3 -3.2 4.5 -.6z" fill="#e0b276" />
        </template>

        <!-- 404：走丢的页码 -->
        <template v-else-if="variant === 'not-found'">
          <circle cx="100" cy="80" r="60" fill="#fbe9dd" opacity="0.8" />
          <ellipse cx="100" cy="143" rx="56" ry="6" fill="rgba(74,54,38,.08)" />
          <text
            x="100"
            y="96"
            text-anchor="middle"
            font-family="Georgia, 'Times New Roman', serif"
            font-size="62"
            font-weight="700"
            fill="#c65f3e"
            letter-spacing="-2"
          >
            404
          </text>
          <path d="M68 110 q 32 12 64 0" stroke="#d9b49e" stroke-width="2.4" stroke-linecap="round" stroke-dasharray="1 8" />
          <path d="M44 52 q 8 -7 16 0" stroke="#d2ad92" stroke-width="1.6" stroke-linecap="round" />
          <path d="M150 46 l2.4 5 5.4 .7 -4 3.8 1 5.3 -4.8 -2.6 -4.8 2.6 1 -5.3 -4 -3.8 5.4 -.7z" fill="#e0b276" />
          <circle cx="152" cy="118" r="4" fill="#c9d5c0" />
          <circle cx="48" cy="112" r="2.6" fill="#e5b59d" />
        </template>

        <!-- 仅自己可见 / 私密 -->
        <template v-else>
          <circle cx="100" cy="80" r="60" fill="#eee5eb" opacity="0.85" />
          <ellipse cx="100" cy="143" rx="50" ry="6" fill="rgba(74,54,38,.08)" />
          <path d="M76 74 V61 a24 24 0 0 1 48 0 v13" stroke="#7f6676" stroke-width="7" stroke-linecap="round" />
          <rect x="62" y="72" width="76" height="58" rx="14" fill="#fffdf9" stroke="#b99eaf" stroke-width="1.8" />
          <rect x="70" y="80" width="60" height="42" rx="9" fill="#f0e6ec" />
          <circle cx="100" cy="97" r="7" fill="#7f6676" />
          <path d="M100 103 v9" stroke="#7f6676" stroke-width="4.5" stroke-linecap="round" />
          <path d="M161 48 l2 4.2 4.5 .6 -3.3 3.2 .8 4.4 -4 -2.2 -4 2.2 .8 -4.4 -3.3 -3.2 4.5 -.6z" fill="#d8b991" />
        </template>
      </svg>
    </div>

    <h2 class="empty-state__title">{{ title }}</h2>
    <p v-if="description" class="empty-state__desc">{{ description }}</p>
    <div v-if="$slots.default" class="empty-state__actions">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  padding: 42px 24px 52px;
}

.empty-state__art {
  width: 196px;
  max-width: 66vw;
  margin-bottom: 6px;
  animation: empty-float 6s ease-in-out infinite;
}

.empty-state__art svg {
  width: 100%;
  height: auto;
  overflow: visible;
}

.empty-state__title {
  font-family: var(--font-display);
  font-size: 23px;
  font-weight: 700;
  line-height: 1.4;
  color: var(--ink);
  letter-spacing: 0.01em;
}

.empty-state__desc {
  max-width: 440px;
  margin-top: 9px;
  color: var(--muted);
  font-size: 13.5px;
  line-height: 1.8;
  white-space: pre-line;
  overflow-wrap: anywhere;
  text-wrap: pretty;
}

.empty-state__actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
  margin-top: 22px;
}

.empty-state.is-compact {
  padding: 24px 16px 28px;
}

.empty-state.is-compact .empty-state__art {
  width: 132px;
}

.empty-state.is-compact .empty-state__title {
  font-size: 18px;
}

@keyframes empty-float {
  0%,
  100% {
    transform: translateY(0);
  }
  50% {
    transform: translateY(-6px);
  }
}

@media (max-width: 560px) {
  .empty-state {
    padding: 26px 14px 36px;
  }

  .empty-state__art {
    width: 164px;
  }

  .empty-state__title {
    font-size: 20px;
  }
}
</style>
