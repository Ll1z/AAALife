<script setup lang="ts">
import BrandMark from './BrandMark.vue'

withDefaults(
  defineProps<{
    eyebrow?: string
    headlineTop?: string
    headlineBottom?: string
    caption?: string
  }>(),
  {
    eyebrow: 'AAALIFE · 拾光集',
    headlineTop: '把日常，',
    headlineBottom: '收进一册温柔里。',
    caption: '轻盈的照片与短视频手账 —— 三档可见范围，只与重要的人分享。',
  },
)
</script>

<template>
  <div class="auth-page">
    <div class="container">
      <div class="auth-shell">
        <!-- 左侧：品牌画报 -->
        <aside class="auth-showcase">
          <div class="showcase-glow" aria-hidden="true"></div>
          <div class="showcase-hill showcase-hill--far" aria-hidden="true"></div>
          <div class="showcase-hill showcase-hill--near" aria-hidden="true"></div>
          <div class="showcase-grain" aria-hidden="true"></div>

          <div class="showcase-top">
            <RouterLink to="/" class="showcase-brand" aria-label="AAALife 拾光集">
              <BrandMark :size="40" />
              <span class="showcase-brand__text">
                <span class="showcase-brand__name">AAALife</span>
                <span class="showcase-brand__tag">拾光集</span>
              </span>
            </RouterLink>
            <span class="showcase-vol">VOL. 01</span>
          </div>

          <div class="showcase-main">
            <p class="showcase-eyebrow">{{ eyebrow }}</p>
            <h1 class="showcase-headline">
              <span>{{ headlineTop }}</span>
              <span>{{ headlineBottom }}</span>
            </h1>
            <p class="showcase-caption">{{ caption }}</p>
          </div>

          <div class="showcase-bottom">
            <ul class="showcase-features" aria-label="产品特点">
              <li>三档可见范围</li>
              <li>照片与短视频</li>
              <li>原图下载</li>
            </ul>

            <div class="showcase-collage" aria-hidden="true">
              <figure class="polaroid polaroid--a">
                <div class="polaroid__img polaroid__img--sea">
                  <i class="polaroid__sun"></i>
                  <i class="polaroid__hill polaroid__hill--a"></i>
                  <i class="polaroid__hill polaroid__hill--b"></i>
                </div>
                <figcaption>夏末的海</figcaption>
              </figure>
              <figure class="polaroid polaroid--b">
                <div class="polaroid__img polaroid__img--meadow">
                  <i class="polaroid__sun"></i>
                  <i class="polaroid__hill polaroid__hill--a"></i>
                  <i class="polaroid__hill polaroid__hill--b"></i>
                </div>
                <figcaption>周末的光</figcaption>
              </figure>
              <figure class="polaroid polaroid--c">
                <div class="polaroid__img polaroid__img--dusk">
                  <i class="polaroid__sun"></i>
                  <i class="polaroid__hill polaroid__hill--a"></i>
                  <i class="polaroid__hill polaroid__hill--b"></i>
                </div>
                <figcaption>第 101 天</figcaption>
              </figure>
            </div>
          </div>
        </aside>

        <!-- 右侧：表单区 -->
        <main class="auth-panel">
          <div class="auth-panel__inner">
            <slot />
          </div>
          <p class="auth-panel__note">AAALife 拾光集 · 轻量、私密，只与重要的人分享</p>
        </main>
      </div>
    </div>
  </div>
</template>

<style scoped>
.auth-page {
  flex: 1 0 auto;
  display: flex;
  align-items: center;
  width: 100%;
  min-height: 100vh;
  min-height: 100dvh;
  padding: 28px 0;
}

.auth-page .container {
  max-width: calc(1160px + var(--gutter) * 2);
}

.auth-shell {
  display: grid;
  grid-template-columns: minmax(0, 1.02fr) minmax(0, 0.98fr);
  min-height: 700px;
  border-radius: 36px;
  overflow: hidden;
  background: var(--card);
  border: 1px solid rgba(255, 255, 255, 0.72);
  box-shadow:
    0 46px 110px -52px rgba(72, 45, 26, 0.52),
    0 8px 24px rgba(72, 45, 26, 0.06);
  animation: auth-rise 0.55s var(--ease-out) both;
}

@keyframes auth-rise {
  from {
    opacity: 0;
    transform: translateY(16px) scale(0.992);
  }
  to {
    opacity: 1;
    transform: translateY(0) scale(1);
  }
}

/* ---------------- 左侧画报 ---------------- */

.auth-showcase {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 36px 40px 34px;
  overflow: hidden;
  color: #fff7ec;
  background:
    radial-gradient(520px 420px at 88% 4%, rgba(255, 226, 184, 0.55), transparent 62%),
    linear-gradient(152deg, #a4482b 0%, #be5c3c 36%, #d27f58 68%, #e3a87e 100%);
  isolation: isolate;
}

.showcase-glow {
  position: absolute;
  width: 340px;
  height: 340px;
  right: -70px;
  top: 40px;
  border-radius: 50%;
  background: radial-gradient(circle at 50% 50%, rgba(255, 238, 205, 0.72), rgba(255, 228, 188, 0.16) 46%, transparent 68%);
  z-index: -1;
}

.showcase-glow::after {
  content: '';
  position: absolute;
  inset: 92px;
  border-radius: 50%;
  background: rgba(255, 246, 227, 0.85);
  box-shadow: 0 0 60px 14px rgba(255, 238, 204, 0.45);
}

.showcase-grain {
  position: absolute;
  inset: 0;
  z-index: -1;
  opacity: 0.35;
  mix-blend-mode: soft-light;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='150' height='150' viewBox='0 0 150 150'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.82' numOctaves='2' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)' opacity='0.55'/%3E%3C/svg%3E");
}

.showcase-hill {
  position: absolute;
  z-index: -1;
  right: -18%;
  left: -18%;
  border-radius: 50% 50% 0 0;
  pointer-events: none;
}

.showcase-hill--far {
  bottom: -18%;
  height: 42%;
  background: rgba(122, 55, 38, 0.34);
  transform: rotate(-4deg);
}

.showcase-hill--near {
  bottom: -30%;
  left: -10%;
  right: -30%;
  height: 46%;
  background: rgba(78, 39, 29, 0.36);
  transform: rotate(3deg);
}

.showcase-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  position: relative;
  z-index: 1;
}

.showcase-brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  border-radius: 14px;
  color: #fff8ee;
}

.showcase-brand :deep(.brand-mark) {
  box-shadow: 0 0 0 1px rgba(255, 248, 236, 0.28);
  filter: drop-shadow(0 6px 14px rgba(70, 30, 18, 0.32));
}

.showcase-brand__text {
  display: inline-flex;
  align-items: baseline;
  gap: 8px;
}

.showcase-brand__name {
  font-family: var(--font-display);
  font-size: 21px;
  font-weight: 700;
  line-height: 1;
  letter-spacing: 0.01em;
}

.showcase-brand__tag {
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.2em;
  color: rgba(255, 247, 236, 0.72);
  padding-left: 8px;
  border-left: 1px solid rgba(255, 247, 236, 0.3);
}

.showcase-vol {
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.18em;
  color: rgba(255, 247, 236, 0.6);
  padding: 5px 10px;
  border: 1px solid rgba(255, 247, 236, 0.24);
  border-radius: 999px;
  white-space: nowrap;
}

.showcase-main {
  position: relative;
  z-index: 1;
  margin-top: clamp(42px, 7vh, 68px);
  max-width: 480px;
}

.showcase-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.22em;
  color: rgba(255, 247, 236, 0.76);
  text-transform: uppercase;
}

.showcase-eyebrow::before {
  content: '';
  width: 22px;
  height: 1px;
  background: currentColor;
  opacity: 0.65;
}

.showcase-headline {
  margin-top: 16px;
  font-family: var(--font-cn-display);
  font-size: clamp(34px, 3.5vw, 48px);
  font-weight: 700;
  line-height: 1.32;
  letter-spacing: 0.02em;
  color: #fff9f0;
  text-shadow: 0 10px 34px rgba(84, 34, 18, 0.22);
}

.showcase-headline span {
  display: block;
}

.showcase-caption {
  margin-top: 20px;
  max-width: 340px;
  font-size: 13.5px;
  line-height: 1.9;
  letter-spacing: 0.03em;
  color: rgba(255, 248, 238, 0.84);
}

.showcase-bottom {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 14px;
  margin-top: auto;
  padding-top: 34px;
}

.showcase-features {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.showcase-features li {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 11.5px;
  font-weight: 500;
  letter-spacing: 0.05em;
  color: rgba(255, 248, 238, 0.88);
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid rgba(255, 247, 236, 0.22);
  background: rgba(255, 247, 236, 0.09);
  backdrop-filter: blur(6px);
  -webkit-backdrop-filter: blur(6px);
}

.showcase-features li::before {
  content: '';
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #ffe3b4;
  box-shadow: 0 0 0 2px rgba(255, 227, 180, 0.22);
}

/* 拍立得拼贴 */
.showcase-collage {
  display: flex;
  align-items: flex-end;
  flex: none;
  padding-right: 4px;
  padding-bottom: 2px;
}

.polaroid {
  position: relative;
  width: 104px;
  margin: 0;
  padding: 7px 7px 8px;
  background: #fffaf1;
  border-radius: 5px;
  box-shadow:
    0 18px 34px -16px rgba(54, 24, 12, 0.55),
    0 2px 5px rgba(54, 24, 12, 0.16);
}

.polaroid::before {
  content: '';
  position: absolute;
  top: -8px;
  left: 50%;
  width: 40px;
  height: 15px;
  transform: translateX(-50%) rotate(-3deg);
  background: rgba(246, 222, 172, 0.82);
  border-left: 1px dashed rgba(140, 100, 50, 0.18);
  border-right: 1px dashed rgba(140, 100, 50, 0.18);
  z-index: 2;
}

.polaroid--a {
  transform: rotate(-8deg) translateY(2px);
  z-index: 1;
}

.polaroid--b {
  transform: rotate(3deg) translateY(-12px);
  margin-left: -22px;
  z-index: 3;
}

.polaroid--c {
  transform: rotate(9deg) translateY(6px);
  margin-left: -20px;
  z-index: 2;
}

.polaroid__img {
  position: relative;
  aspect-ratio: 1 / 1;
  border-radius: 2px;
  overflow: hidden;
}

.polaroid__img--sea {
  background: linear-gradient(180deg, #f9d8b3 0%, #efb08b 47%, #9cb6ac 48%, #5d8384 100%);
}

.polaroid__img--meadow {
  background: linear-gradient(180deg, #e6edd9 0%, #bdd2ac 46%, #8ba57e 47%, #5d7b5c 100%);
}

.polaroid__img--dusk {
  background: linear-gradient(180deg, #f8dbc9 0%, #e9a9a5 46%, #b77e8a 47%, #7b5563 100%);
}

.polaroid__sun {
  position: absolute;
  top: 16%;
  right: 20%;
  width: 27%;
  aspect-ratio: 1;
  border-radius: 50%;
  background: #fff1cf;
  box-shadow: 0 0 0 6px rgba(255, 241, 207, 0.26);
}

.polaroid__hill {
  position: absolute;
  border-radius: 50% 50% 0 0;
  display: block;
}

.polaroid__hill--a {
  left: -22%;
  right: 12%;
  bottom: -24%;
  height: 60%;
  background: rgba(56, 78, 72, 0.82);
  transform: rotate(-5deg);
}

.polaroid__hill--b {
  left: 24%;
  right: -28%;
  bottom: -30%;
  height: 52%;
  background: rgba(40, 58, 54, 0.9);
  transform: rotate(4deg);
}

.polaroid--b .polaroid__hill--a {
  background: rgba(82, 110, 82, 0.86);
}

.polaroid--b .polaroid__hill--b {
  background: rgba(59, 84, 60, 0.92);
}

.polaroid--c .polaroid__hill--a {
  background: rgba(94, 62, 76, 0.82);
}

.polaroid--c .polaroid__hill--b {
  background: rgba(65, 42, 54, 0.9);
}

.polaroid figcaption {
  margin-top: 6px;
  font-family: var(--font-cn-display);
  font-size: 10px;
  letter-spacing: 0.04em;
  color: #756354;
  text-align: center;
  line-height: 1.2;
  white-space: nowrap;
}

/* ---------------- 右侧表单区 ---------------- */

.auth-panel {
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: stretch;
  padding: 36px clamp(26px, 4vw, 56px) 28px;
  background:
    radial-gradient(420px 280px at 100% 0%, rgba(248, 231, 215, 0.7), transparent 70%),
    linear-gradient(180deg, rgba(255, 253, 249, 0.96), rgba(252, 247, 239, 0.9));
}

.auth-panel__inner {
  width: 100%;
  max-width: 408px;
  margin: auto;
}

.auth-panel__note {
  margin-top: 26px;
  text-align: center;
  color: var(--muted-light);
  font-size: 11px;
  letter-spacing: 0.06em;
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 980px) {
  .auth-shell {
    grid-template-columns: minmax(0, 1fr);
    min-height: 0;
    border-radius: 30px;
  }

  .auth-showcase {
    padding: 22px 24px 24px;
    min-height: 0;
  }

  .showcase-main {
    margin-top: 24px;
    max-width: 520px;
  }

  .showcase-headline {
    font-size: clamp(28px, 5.4vw, 38px);
    margin-top: 10px;
    line-height: 1.3;
  }

  .showcase-headline span {
    display: inline;
  }

  .showcase-caption {
    margin-top: 10px;
    font-size: 12.5px;
    line-height: 1.7;
    max-width: 480px;
  }

  .showcase-bottom {
    display: none;
  }

  .showcase-glow {
    width: 240px;
    height: 240px;
    top: -60px;
    right: -40px;
  }

  .showcase-glow::after {
    inset: 68px;
  }

  .showcase-hill--far {
    bottom: -60%;
    height: 96%;
  }

  .showcase-hill--near {
    bottom: -80%;
    height: 96%;
  }

  .auth-panel {
    padding: 28px clamp(20px, 5vw, 44px) 24px;
  }

  .auth-panel__inner {
    max-width: 440px;
  }

  .auth-panel__note {
    margin-top: 20px;
  }
}

@media (max-width: 560px) {
  .auth-page {
    padding: 12px 0 16px;
    align-items: flex-start;
  }

  .auth-page .container {
    padding-left: 10px;
    padding-right: 10px;
  }

  .auth-shell {
    border-radius: 23px;
  }

  .auth-showcase {
    padding: 17px 18px 19px;
  }

  .showcase-brand :deep(.brand-mark) {
    width: 34px;
    height: 34px;
  }

  .showcase-brand__name {
    font-size: 19px;
  }

  .showcase-vol {
    display: none;
  }

  .showcase-main {
    margin-top: 18px;
  }

  .showcase-eyebrow {
    font-size: 9.5px;
  }

  .showcase-headline {
    font-size: 27px;
    margin-top: 8px;
  }

  .showcase-caption {
    font-size: 12px;
    margin-top: 8px;
    line-height: 1.65;
  }

  .auth-panel {
    padding: 22px 18px 20px;
  }

  .auth-panel__note {
    font-size: 10px;
    margin-top: 16px;
  }
}
</style>
