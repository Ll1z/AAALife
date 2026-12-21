<script setup lang="ts">
import { computed, useId } from 'vue'
import { hashString } from '@/utils/format'

/**
 * 主页封面：原创 SVG 风景插画（暖色 / 鼠尾草 / 暮色粉 / 海盐 / 蜜金 五套配色，按用户名稳定取色）。
 * 纯装饰，不承载用户内容；带轻微颗粒与光晕，保持手账与胶片气息。
 */
const props = defineProps<{ seed: string }>()

const uid = useId().replace(/[^a-zA-Z0-9_-]/g, '')

interface Palette {
  skyTop: string
  skyBottom: string
  sun: string
  glow: string
  far: string
  mid: string
  near: string
  ink: string
}

const PALETTES: Palette[] = [
  {
    skyTop: '#f8dfc4',
    skyBottom: '#efb18b',
    sun: '#fff3d4',
    glow: '#ffd39e',
    far: '#dc9678',
    mid: '#bd6b55',
    near: '#8b493d',
    ink: '#5a322a',
  },
  {
    skyTop: '#e9efdb',
    skyBottom: '#b8cfa9',
    sun: '#fff1cb',
    glow: '#f5e2ae',
    far: '#a9c19a',
    mid: '#7e9c78',
    near: '#58735a',
    ink: '#3d5342',
  },
  {
    skyTop: '#f9e3dd',
    skyBottom: '#e9b5b6',
    sun: '#fff5e6',
    glow: '#ffd6cc',
    far: '#d9999d',
    mid: '#b5707e',
    near: '#82505d',
    ink: '#593943',
  },
  {
    skyTop: '#e3efed',
    skyBottom: '#b0d0cd',
    sun: '#fff2d3',
    glow: '#f5e5b8',
    far: '#98bcbb',
    mid: '#6a9799',
    near: '#476f75',
    ink: '#304c52',
  },
  {
    skyTop: '#f7ead0',
    skyBottom: '#e8c68f',
    sun: '#fff8e2',
    glow: '#ffe7ac',
    far: '#ddb272',
    mid: '#be8d4d',
    near: '#896439',
    ink: '#5b432a',
  },
]

const palette = computed<Palette>(() => {
  const index = hashString(props.seed || 'aaalife') % PALETTES.length
  return PALETTES[index] ?? PALETTES[0]!
})
</script>

<template>
  <div class="hero-cover" aria-hidden="true">
    <svg
      class="hero-cover__art"
      viewBox="0 0 1200 340"
      preserveAspectRatio="xMidYMid slice"
      focusable="false"
    >
      <defs>
        <linearGradient :id="`hc-sky-${uid}`" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" :stop-color="palette.skyTop" />
          <stop offset="0.68" :stop-color="palette.skyBottom" />
          <stop offset="1" :stop-color="palette.far" />
        </linearGradient>
        <radialGradient :id="`hc-glow-${uid}`" cx="0.5" cy="0.5" r="0.5">
          <stop offset="0" :stop-color="palette.sun" stop-opacity="0.95" />
          <stop offset="0.42" :stop-color="palette.glow" stop-opacity="0.55" />
          <stop offset="1" :stop-color="palette.glow" stop-opacity="0" />
        </radialGradient>
        <linearGradient :id="`hc-fade-${uid}`" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stop-color="#2d251f" stop-opacity="0" />
          <stop offset="1" stop-color="#2d251f" stop-opacity="0.24" />
        </linearGradient>
      </defs>

      <rect width="1200" height="340" :fill="`url(#hc-sky-${uid})`" />

      <!-- 日光晕 -->
      <circle cx="890" cy="112" r="190" :fill="`url(#hc-glow-${uid})`" />
      <circle cx="890" cy="112" r="76" :fill="palette.sun" opacity="0.22" />
      <circle cx="890" cy="112" r="50" :fill="palette.sun" opacity="0.96" />
      <circle
        cx="890"
        cy="112"
        r="88"
        fill="none"
        :stroke="palette.sun"
        stroke-opacity="0.28"
        stroke-width="1.2"
        stroke-dasharray="2 9"
      />

      <!-- 薄云 -->
      <g :fill="palette.sun" opacity="0.34">
        <path d="M170 92 c22 -18 58 -20 80 -4 c16 -14 50 -14 66 4 c20 0 38 6 46 16 h-200 c-8 -6 -2 -13 8 -16 z" />
        <path d="M520 138 c16 -12 42 -13 58 -3 c12 -10 36 -9 47 3 c14 0 27 5 33 12 h-144 c-6 -5 -1 -10 6 -12 z" opacity="0.7" />
        <path d="M1010 64 c14 -11 38 -12 52 -3 c11 -9 32 -8 42 3 c13 0 24 4 30 10 h-130 c-5 -4 0 -8 6 -10 z" opacity="0.55" />
      </g>

      <!-- 远山 -->
      <path
        d="M0 236 C 120 196 210 214 330 196 C 460 176 540 218 660 204 C 790 188 880 214 990 196 C 1070 184 1140 200 1200 186 L1200 340 L0 340 Z"
        :fill="palette.far"
        opacity="0.62"
      />
      <!-- 中景 -->
      <path
        d="M0 262 C 150 222 286 250 430 236 C 590 220 700 264 860 242 C 980 226 1090 248 1200 232 L1200 340 L0 340 Z"
        :fill="palette.mid"
        opacity="0.86"
      />
      <!-- 近景 -->
      <path
        d="M0 302 C 150 262 310 280 470 286 C 660 292 790 252 970 274 C 1080 288 1140 274 1200 266 L1200 340 L0 340 Z"
        :fill="palette.near"
      />

      <!-- 山脊纹理 -->
      <g fill="none" :stroke="palette.ink" stroke-opacity="0.2" stroke-width="1.4" stroke-linecap="round">
        <path d="M70 258 C 170 238 250 252 336 246" />
        <path d="M560 254 C 650 242 730 258 820 250" />
        <path d="M960 258 C 1030 250 1100 258 1160 250" />
        <path d="M140 292 C 260 274 360 286 450 288" />
        <path d="M760 286 C 860 270 960 282 1050 280" />
      </g>

      <!-- 飞鸟 -->
      <g fill="none" :stroke="palette.ink" stroke-opacity="0.46" stroke-width="2" stroke-linecap="round">
        <path d="M704 92 q 9 -9 18 0 q 9 -9 18 0" />
        <path d="M744 70 q 6 -6 12 0 q 6 -6 12 0" />
        <path d="M676 118 q 5 -5 10 0 q 5 -5 10 0" opacity="0.7" />
      </g>

      <!-- 细小的光点 -->
      <g :fill="palette.sun" opacity="0.7">
        <circle cx="128" cy="150" r="2.2" />
        <circle cx="252" cy="112" r="1.6" />
        <circle cx="380" cy="164" r="1.8" />
        <circle cx="608" cy="98" r="1.4" />
        <circle cx="1024" cy="154" r="2" />
        <circle cx="1128" cy="104" r="1.5" />
      </g>

      <!-- 前景草叶剪影 -->
      <g :fill="palette.ink" opacity="0.26">
        <path d="M76 340 c2 -26 8 -44 20 -58 c-2 22 0 42 6 58 z" />
        <path d="M104 340 c-2 -20 2 -38 12 -52 c0 18 4 36 10 52 z" />
        <path d="M1092 340 c2 -30 10 -48 22 -62 c-2 24 0 44 6 62 z" />
        <path d="M1120 340 c-2 -22 4 -40 14 -54 c0 18 4 36 10 54 z" />
        <path d="M1146 340 c0 -18 6 -32 14 -42 c0 14 0 30 4 42 z" />
      </g>

      <rect width="1200" height="340" :fill="`url(#hc-fade-${uid})`" />
    </svg>
    <div class="hero-cover__grain"></div>
  </div>
</template>

<style scoped>
.hero-cover {
  position: absolute;
  inset: 0;
  overflow: hidden;
  pointer-events: none;
}

.hero-cover__art {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.hero-cover__grain {
  position: absolute;
  inset: 0;
  opacity: 0.3;
  mix-blend-mode: soft-light;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='140' height='140' viewBox='0 0 140 140'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.85' numOctaves='2' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)' opacity='0.5'/%3E%3C/svg%3E");
}

.hero-cover::after {
  content: '';
  position: absolute;
  inset: 0;
  background: linear-gradient(180deg, rgba(255, 249, 240, 0.1) 0%, rgba(45, 37, 31, 0.06) 62%, rgba(45, 37, 31, 0.2) 100%);
}
</style>
