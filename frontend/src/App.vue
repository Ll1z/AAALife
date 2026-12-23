<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useAdminStore } from '@/stores/admin'
import SiteHeader from '@/components/SiteHeader.vue'
import SiteFooter from '@/components/SiteFooter.vue'
import BootSplash from '@/components/BootSplash.vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'
import UploadDialog from '@/components/UploadDialog.vue'
import UploadDock from '@/components/UploadDock.vue'

const route = useRoute()
const auth = useAuthStore()
const admin = useAdminStore()

/**
 * 第 3 期管理后台使用完全独立的外壳（无 SiteHeader / SiteFooter / 用户弹窗）。
 * 首次路由尚未解析时按 location.pathname 兜底，避免直接打开 /admin/** 时闪现用户版启动画面。
 */
const isAdminArea = computed(() => {
  const path = route.path
  if (path === '/admin' || path.startsWith('/admin/')) return true
  return (
    route.name === undefined &&
    (window.location.pathname === '/admin' || window.location.pathname.startsWith('/admin/'))
  )
})

/** 用户前台：等待启动 refresh 完成并且首个路由解析完成，避免游客/登录态 UI 闪烁 */
const ready = computed(() => auth.initialized && route.name !== undefined)
/** 管理后台：等待独立 admin initialize（POST /api/admin/auth/refresh）与首个路由解析完成 */
const adminReady = computed(() => admin.initialized && route.name !== undefined)
const showChrome = computed(() => route.meta.chrome !== false)

/** 同一主页内筛选/分页仅变化 query 时不重建页面；切换用户名或其他页面时重建 */
function viewKey(current: RouteLocationNormalizedLoaded): string {
  if (current.name === 'profile') return `profile-${String(current.params.username ?? '')}`
  return String(current.name ?? current.path)
}

/** /admin/login 独立成页；其余 /admin/** 共用 AdminLayout（子页面在内部嵌套 RouterView 切换） */
function adminViewKey(current: RouteLocationNormalizedLoaded): string {
  if (current.matched[0]?.path === '/admin') return 'admin-layout'
  return String(current.name ?? current.path)
}
</script>

<template>
  <!-- ============ 第 3 期：独立管理后台外壳（深墨 / 暖金） ============ -->
  <div v-if="isAdminArea" class="admin-app-root">
    <template v-if="adminReady">
      <RouterView v-slot="{ Component, route: current }">
        <Transition name="admin-page" mode="out-in">
          <component :is="Component" :key="adminViewKey(current)" />
        </Transition>
      </RouterView>
    </template>
    <div v-else class="admin-boot" role="status" aria-live="polite">
      <div class="admin-boot__seal" aria-hidden="true">拾</div>
      <p class="admin-boot__title">半亩 管理台</p>
      <p class="admin-boot__text">正在校验管理员会话<span aria-hidden="true">…</span></p>
      <span class="admin-boot__bar" aria-hidden="true"><i></i></span>
    </div>
  </div>

  <!-- ============ 第 1 / 2 期：普通用户前台（保持不变） ============ -->
  <div v-else class="app-shell">
    <div class="ambient" aria-hidden="true">
      <span class="ambient__blob ambient__blob--a"></span>
      <span class="ambient__blob ambient__blob--b"></span>
      <span class="ambient__blob ambient__blob--c"></span>
      <span class="ambient__grain"></span>
    </div>

    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <template v-if="ready">
      <SiteHeader v-if="showChrome" />

      <main id="main-content" class="site-main" tabindex="-1">
        <RouterView v-slot="{ Component, route: current }">
          <Transition name="page" mode="out-in">
            <component :is="Component" :key="viewKey(current)" />
          </Transition>
        </RouterView>
      </main>

      <SiteFooter v-if="showChrome" />

      <!-- 第 4c 期 · 应用内后台上传：全局单例 manager 的 UI（普通用户前台；/admin 分支不渲染） -->
      <UploadDock />
      <UploadDialog />
    </template>

    <BootSplash v-else />

    <!-- 修改密码弹窗为全局单例：顶部用户菜单 / 主页入口共用；管理后台不渲染 -->
    <ChangePasswordDialog />
  </div>
</template>

<style scoped>
.skip-link {
  position: fixed;
  top: -60px;
  left: 16px;
  z-index: 5000;
  padding: 10px 16px;
  border-radius: 999px;
  background: var(--ink);
  color: #fff9f0;
  font-size: 13px;
  font-weight: 600;
  box-shadow: var(--shadow-md);
  transition: top 0.2s ease;
}

.skip-link:focus-visible {
  top: 12px;
  outline: 2px solid var(--accent-soft);
  outline-offset: 2px;
}

.site-main {
  outline: none;
}

/* ---------------- 管理后台启动过渡（与用户版暖纸 BootSplash 明显区分） ---------------- */

.admin-app-root {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--adm-bg, #14110f);
  color: var(--adm-text, #f2e8d9);
}

.admin-boot {
  position: relative;
  min-height: 100vh;
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 32px 20px;
  background:
    radial-gradient(560px 380px at 50% 22%, rgba(216, 173, 106, 0.14), transparent 70%),
    linear-gradient(160deg, #191512 0%, #0f0d0b 100%);
  text-align: center;
}

.admin-boot__seal {
  display: grid;
  place-items: center;
  width: 58px;
  height: 58px;
  border-radius: 16px;
  border: 1px solid rgba(216, 173, 106, 0.55);
  background: linear-gradient(145deg, rgba(216, 173, 106, 0.2), rgba(216, 173, 106, 0.04));
  color: var(--adm-gold-strong, #edc98c);
  font-family: var(--font-cn-display);
  font-size: 28px;
  font-weight: 700;
  box-shadow:
    0 0 0 6px rgba(216, 173, 106, 0.06),
    0 18px 40px -20px rgba(0, 0, 0, 0.8);
}

.admin-boot__title {
  margin-top: 16px;
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 0.04em;
  color: #f3e9d8;
}

.admin-boot__text {
  margin-top: 6px;
  font-size: 12px;
  letter-spacing: 0.06em;
  color: #a39481;
}

.admin-boot__bar {
  display: block;
  width: 144px;
  height: 2px;
  margin-top: 18px;
  border-radius: 999px;
  background: rgba(216, 173, 106, 0.16);
  overflow: hidden;
}

.admin-boot__bar i {
  display: block;
  width: 42%;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, transparent, #d8ad6a, transparent);
  animation: admin-boot-slide 1.25s ease-in-out infinite;
}

@keyframes admin-boot-slide {
  0% {
    transform: translateX(-110%);
  }
  100% {
    transform: translateX(260%);
  }
}

@media (prefers-reduced-motion: reduce) {
  .admin-boot__bar i {
    animation: none;
    width: 100%;
  }
}
</style>
