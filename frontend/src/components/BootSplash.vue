<script setup lang="ts">
import BrandMark from './BrandMark.vue'
</script>

<template>
  <div class="boot-splash" role="status" aria-live="polite" aria-label="正在载入拾光集">
    <div class="boot-splash__inner">
      <div class="boot-splash__mark">
        <span class="boot-splash__halo" aria-hidden="true"></span>
        <BrandMark :size="64" />
      </div>
      <p class="boot-splash__brand">AAALife <span>拾光集</span></p>
      <p class="boot-splash__text">正在翻开你的拾光集<span class="boot-splash__dots" aria-hidden="true">…</span></p>
      <div class="boot-splash__bar" aria-hidden="true"><i></i></div>
    </div>
  </div>
</template>

<style scoped>
.boot-splash {
  min-height: 100vh;
  min-height: 100dvh;
  display: grid;
  place-items: center;
  padding: 32px 20px;
}

.boot-splash__inner {
  display: flex;
  flex-direction: column;
  align-items: center;
  animation: boot-rise 0.6s var(--ease-out) both;
}

.boot-splash__mark {
  position: relative;
  display: grid;
  place-items: center;
  margin-bottom: 22px;
}

.boot-splash__halo {
  position: absolute;
  inset: -26px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(233, 171, 132, 0.42), rgba(233, 171, 132, 0) 68%);
  animation: boot-pulse 2.2s ease-in-out infinite;
}

.boot-splash__brand {
  font-family: var(--font-display);
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 0.01em;
  color: var(--ink);
}

.boot-splash__brand span {
  font-family: var(--font-sans);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.24em;
  color: var(--muted);
  margin-left: 8px;
  vertical-align: middle;
}

.boot-splash__text {
  margin-top: 8px;
  color: var(--muted);
  font-size: 13px;
  letter-spacing: 0.04em;
}

.boot-splash__bar {
  width: 132px;
  height: 3px;
  margin-top: 22px;
  border-radius: 999px;
  background: rgba(74, 54, 38, 0.1);
  overflow: hidden;
}

.boot-splash__bar i {
  display: block;
  width: 46%;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #d98763, var(--accent));
  animation: boot-slide 1.25s ease-in-out infinite;
}

@keyframes boot-rise {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@keyframes boot-pulse {
  0%,
  100% {
    opacity: 0.55;
    transform: scale(0.94);
  }
  50% {
    opacity: 1;
    transform: scale(1.04);
  }
}

@keyframes boot-slide {
  0% {
    transform: translateX(-110%);
  }
  100% {
    transform: translateX(260%);
  }
}
</style>
