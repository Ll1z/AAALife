<script setup lang="ts">
import BrandMark from './BrandMark.vue'
</script>

<template>
  <footer class="site-footer">
    <div class="container site-footer__inner">
      <div class="site-footer__brand">
        <BrandMark :size="26" />
        <span class="site-footer__name">AAALife <em>拾光集</em></span>
        <span class="site-footer__dot" aria-hidden="true">·</span>
        <span class="site-footer__line">把日常，收进一册温柔里</span>
      </div>
      <p class="site-footer__meta">轻量私密相册 &amp; 短视频分享 · 第 2 期 · 好友体系</p>
    </div>
  </footer>
</template>

<style scoped>
.site-footer {
  margin-top: 44px;
  padding: 22px 0 34px;
}

.site-footer__inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding-top: 22px;
  border-top: 1px solid var(--line);
}

.site-footer__brand {
  display: flex;
  align-items: center;
  gap: 9px;
  flex-wrap: wrap;
  color: var(--muted);
  font-size: 12.5px;
}

.site-footer__name {
  font-family: var(--font-display);
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-soft);
  letter-spacing: 0.01em;
}

.site-footer__name em {
  font-style: normal;
  font-family: var(--font-sans);
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.2em;
  color: var(--muted);
  margin-left: 5px;
}

.site-footer__dot {
  color: var(--muted-light);
}

.site-footer__line {
  letter-spacing: 0.05em;
}

.site-footer__meta {
  color: var(--muted-light);
  font-size: 11.5px;
  letter-spacing: 0.04em;
}

@media (max-width: 640px) {
  .site-footer {
    margin-top: 28px;
    padding-bottom: 24px;
  }

  .site-footer__inner {
    justify-content: center;
    text-align: center;
    gap: 8px;
  }

  .site-footer__line,
  .site-footer__dot {
    display: none;
  }
}
</style>
